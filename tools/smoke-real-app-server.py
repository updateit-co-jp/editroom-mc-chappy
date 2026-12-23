#!/usr/bin/env python3
"""Unauthenticated, isolated Codex App Server lifecycle smoke test.

Usage:
    python3 tools/smoke-real-app-server.py --mock
    python3 tools/smoke-real-app-server.py --codex codex --expect-version 0.163.0

The live test never starts a model turn, logs in, or modifies a user project.
It creates threads under a temporary CODEX_HOME and temporary cwd only.
"""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import queue
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_TIMEOUT = 30.0


class ProtocolFailure(RuntimeError):
    pass


class StdioClient:
    def __init__(self, command: list[str], cwd: Path, environment: dict[str, str]):
        self.process = subprocess.Popen(
            command, cwd=str(cwd), env=environment, stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0,
        )
        self._messages: queue.Queue[dict[str, Any] | BaseException | None] = queue.Queue()
        self._stderr: list[str] = []
        self._next_id = 1
        threading.Thread(target=self._read_stdout, daemon=True).start()
        threading.Thread(target=self._read_stderr, daemon=True).start()

    def _read_stdout(self) -> None:
        try:
            assert self.process.stdout is not None
            for raw in self.process.stdout:
                if len(raw) > 8 * 1024 * 1024:
                    raise ProtocolFailure("App Server emitted an oversized JSON-RPC frame")
                try:
                    message = json.loads(raw)
                except (ValueError, UnicodeDecodeError) as error:
                    raise ProtocolFailure("Non-JSON content appeared on App Server stdout") from error
                if not isinstance(message, dict):
                    raise ProtocolFailure("App Server output was not a JSON-RPC object")
                self._messages.put(message)
        except BaseException as error:
            self._messages.put(error)
        finally:
            self._messages.put(None)

    def _read_stderr(self) -> None:
        assert self.process.stderr is not None
        for raw in self.process.stderr:
            text = raw.decode("utf-8", errors="replace").strip()
            if text:
                self._stderr.append(text[:300])
                if len(self._stderr) > 16:
                    self._stderr.pop(0)

    def _diagnostic(self) -> str:
        tail = " | ".join(self._stderr[-4:])
        return f"process={self.process.poll()} stderr={tail[:800]}"

    def notify(self, method: str, params: dict[str, Any] | None = None) -> None:
        self._send({"method": method, "params": params or {}})

    def _send(self, message: dict[str, Any]) -> None:
        if self.process.poll() is not None:
            raise ProtocolFailure(f"App Server exited: {self._diagnostic()}")
        assert self.process.stdin is not None
        encoded = (json.dumps(message, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8")
        try:
            self.process.stdin.write(encoded)
            self.process.stdin.flush()
        except (OSError, ValueError) as error:
            raise ProtocolFailure(f"App Server stdin write failed: {self._diagnostic()}") from error

    def request(self, method: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        request_id = self._next_id
        self._next_id += 1
        self._send({"id": request_id, "method": method, "params": params or {}})
        deadline = time.monotonic() + DEFAULT_TIMEOUT
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise ProtocolFailure(f"{method}: timed out ({self._diagnostic()})")
            try:
                message = self._messages.get(timeout=remaining)
            except queue.Empty as error:
                raise ProtocolFailure(f"{method}: no reply ({self._diagnostic()})") from error
            if message is None:
                raise ProtocolFailure(f"{method}: stdout closed ({self._diagnostic()})")
            if isinstance(message, BaseException):
                raise ProtocolFailure(f"{method}: protocol reader failed: {message}") from message
            if "id" not in message:
                # Asynchronous notifications are expected during thread maintenance.
                continue
            if message["id"] != request_id:
                raise ProtocolFailure(f"{method}: unexpected response id {message['id']!r}")
            if "error" in message:
                raise ProtocolFailure(f"{method}: server error: {message['error']!r}")
            if not isinstance(message.get("result"), dict):
                raise ProtocolFailure(f"{method}: invalid result shape: {message!r}")
            return message["result"]

    def close(self) -> None:
        if self.process.stdin:
            try:
                self.process.stdin.close()
            except OSError:
                pass
        try:
            self.process.wait(timeout=4)
        except subprocess.TimeoutExpired:
            self.process.terminate()
            try:
                self.process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(timeout=3)


def check_thread_id(result: dict[str, Any], method: str) -> str:
    thread = result.get("thread")
    if not isinstance(thread, dict) or not isinstance(thread.get("id"), str) or not thread["id"]:
        raise ProtocolFailure(f"{method}: response did not include a thread id")
    return thread["id"]


def await_history_visibility(client: StdioClient, cwd: Path, thread_id: str, archived: bool) -> None:
    # The filesystem archive is synchronous, but state DB/history projections
    # can be observed slightly later on slow hosted Windows/macOS runners.
    deadline = time.monotonic() + 6.0
    while True:
        listing = client.request("thread/list", {
            "limit": 100, "archived": archived, "useStateDbOnly": False,
            "cwd": [str(cwd)],
        })
        if thread_id in [row.get("id") for row in listing.get("data", []) if isinstance(row, dict)]:
            return
        if time.monotonic() >= deadline:
            raise ProtocolFailure(
                f"thread {'archive' if archived else 'unarchive'} not visible in filtered history")
        time.sleep(0.2)


def run_probe(command: list[str], env: dict[str, str], cwd: Path) -> None:
    client = StdioClient(command, cwd, env)
    try:
        hello = client.request("initialize", {
            "clientInfo": {"name": "codex_eclipse_ci", "title": "Codex for Eclipse CI smoke", "version": "1.0.0"},
            "capabilities": {"experimentalApi": True, "optOutNotificationMethods": [
                "item/commandExecution/outputDelta", "item/reasoning/textDelta",
                "item/reasoning/summaryTextDelta", "item/fileChange/outputDelta",
                "item/mcpToolCall/progress",
                "item/plan/delta", "thread/tokenUsage/updated", "thread/status/changed",
            ]},
        })
        if not isinstance(hello.get("userAgent"), str):
            raise ProtocolFailure("initialize: no userAgent")
        client.notify("initialized")

        account = client.request("account/read", {"refreshToken": False})
        if "account" not in account:
            raise ProtocolFailure("account/read: no account field")
        # No model calls, logins, credentials, write operations or network access.
        started = client.request("thread/start", {"cwd": str(cwd)})
        thread_id = check_thread_id(started, "thread/start")
        read = client.request("thread/read", {"threadId": thread_id, "includeTurns": False})
        if check_thread_id(read, "thread/read") != thread_id:
            raise ProtocolFailure("thread/read returned the wrong thread")

        client.request("thread/name/set", {"threadId": thread_id, "name": "Codex Eclipse CI smoke"})
        again = client.request("thread/read", {"threadId": thread_id, "includeTurns": False})
        if check_thread_id(again, "thread/read after rename") != thread_id:
            raise ProtocolFailure("thread/read changed its identity after rename")
        if again["thread"].get("name") != "Codex Eclipse CI smoke":
            raise ProtocolFailure("thread/name/set did not persist the expected name")
        client.request("thread/archive", {"threadId": thread_id})
        await_history_visibility(client, cwd, thread_id, archived=True)
        client.request("thread/unarchive", {"threadId": thread_id})
        await_history_visibility(client, cwd, thread_id, archived=False)
        print(f"PASS App Server lifecycle: initialize/account/thread/start/read/rename/archive/unarchive ({thread_id})")
    finally:
        client.close()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--mock", action="store_true", help="use the repository's fixture server")
    group.add_argument("--codex", help="path to a genuine codex CLI executable")
    parser.add_argument("--expect-version", help="require the specified CLI version before any RPC")
    args = parser.parse_args()
    if args.mock and args.expect_version:
        parser.error("--expect-version applies only to a real CLI")
    if args.mock:
        command = [sys.executable, str(ROOT / "standalone/mock-app-server.py")]
    else:
        binary = shutil.which(args.codex)
        if not binary:
            raise ProtocolFailure(f"Codex executable not found: {args.codex}")
        if args.expect_version:
            version = subprocess.run([binary, "--version"], capture_output=True, text=True,
                                     timeout=15, check=True).stdout.strip()
            if not version.endswith(" " + args.expect_version):
                raise ProtocolFailure(f"expected Codex {args.expect_version}, got {version!r}")
        command = [binary, "app-server"]

    with tempfile.TemporaryDirectory(prefix="codex-eclipse-ci-") as temp:
        base = Path(temp)
        cwd = base / "project"
        cwd.mkdir()
        (cwd / "README.md").write_text("Temporary unauthenticated Codex App Server smoke test.\n", encoding="utf-8")
        # Do not inherit the caller's API credentials, provider overrides or
        # Codex-specific configuration into a smoke which requires no login.
        env = {key: value for key, value in os.environ.items()
               if not key.upper().startswith(("OPENAI_", "CODEX_", "AZURE_OPENAI_"))
               and key.upper() not in ("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY",
                                       "AWS_SESSION_TOKEN", "AWS_PROFILE")}
        env["CODEX_HOME"] = str(base / "codex-home")
        (base / "codex-home").mkdir()
        run_probe(command, env, cwd)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ProtocolFailure, OSError, subprocess.SubprocessError) as exc:
        print(f"FAIL {exc}", file=sys.stderr)
        sys.exit(1)
