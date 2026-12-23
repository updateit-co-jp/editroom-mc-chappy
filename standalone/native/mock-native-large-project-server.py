#!/usr/bin/env python3
"""Actual command-only edits for the native Eclipse collection regression.

The parent process speaks the App Server JSON-RPC protocol. A distinct child
process edits a real SVN working copy immediately after commandExecution starts.
No fileChange items, patch events, turn diffs, or pre-mutation sleeps are emitted.
All paths come from the isolated runner's fixture configuration.
"""
import json
import os
from pathlib import Path
import subprocess
import sys
import threading

if "--version" in sys.argv:
    print("codex-cli 0.162.1 (native command-only regression fixture)")
    raise SystemExit(0)

ROOT = Path(os.environ["CODEX_NATIVE_STATE_DIR"])
CONFIG = json.loads((ROOT / "config.json").read_text())
THREAD = "native-large-thread"


def edit_in_child(turn):
    targets = CONFIG["files"] if turn == "native-large-A" else CONFIG["files"][:1]
    for entry in targets:
        path = Path(entry["path"])
        expected = entry["before"] if turn == "native-large-A" else entry["afterA"]
        assert path.read_bytes() == expected.encode(entry["encoding"]), str(path)
        value = entry["afterA"] if turn == "native-large-A" else entry["afterB"]
        path.write_bytes(value.encode(entry["encoding"]))
    # Check the actual working-copy state with Subversion, not with Git or a
    # fabricated status string. The pre-existing dirty file must still be dirty.
    result = subprocess.run([CONFIG["svn"], "status", CONFIG["checkout"]],
                            check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    (ROOT / (turn + "-svn-status.txt")).write_bytes(result.stdout)
    print(result.stdout.decode("utf-8", errors="replace"), end="")


if len(sys.argv) >= 3 and sys.argv[1] == "--perform-edit":
    edit_in_child(sys.argv[2])
    raise SystemExit(0)

SEND_LOCK = threading.Lock()


def send(value):
    with SEND_LOCK:
        if "method" in value:
            with (ROOT / "emitted-events.jsonl").open("a") as log:
                log.write(json.dumps(value, ensure_ascii=False) + "\n")
        print(json.dumps(value, ensure_ascii=False), flush=True)


def result(request, value):
    send({"id": request["id"], "result": value})


def notify(method, params):
    send({"method": method, "params": {"threadId": THREAD, **params}})


def saved_turns():
    path = ROOT / "turns.json"
    return json.loads(path.read_text()) if path.exists() else []


def save_turn(turn):
    turns = [old for old in saved_turns() if old["id"] != turn["id"]]
    turns.append(turn)
    temporary = ROOT / ("turns-" + str(os.getpid()) + ".tmp")
    temporary.write_text(json.dumps(turns, ensure_ascii=False))
    temporary.replace(ROOT / "turns.json")


def snapshot():
    return {"id": THREAD, "cwd": CONFIG["workspace"], "preview": "Large-project command-only SVN changes",
            "name": "Large-project command-only SVN changes", "model": "native-fixture", "modelProvider": "openai",
            "reasoningEffort": "medium", "createdAt": 1700000000, "updatedAt": 1700000001,
            "status": {"type": "idle"}, "turns": saved_turns()}


def execute_turn(turn):
    try:
        command = [sys.executable, str(Path(__file__).resolve()), "--perform-edit", turn["id"]]
        item = {"id": "command-" + turn["id"], "type": "commandExecution", "status": "inProgress",
                "command": "python3 native_fixture.py --perform-edit " + turn["id"],
                "cwd": CONFIG["checkout"], "commandActions": [], "aggregatedOutput": ""}
        notify("item/started", {"turnId": turn["id"], "item": item})
        child = subprocess.run(command, cwd=CONFIG["checkout"], check=True,
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        completed = {**item, "status": "completed", "exitCode": child.returncode,
                     "aggregatedOutput": child.stdout.decode("utf-8", errors="replace")}
        notify("item/completed", {"turnId": turn["id"], "item": completed})
        files = CONFIG["files"] if turn["id"] == "native-large-A" else CONFIG["files"][:1]
        final = "Status: COMPLETE\n\nChanged Files:\n" + "\n".join(
            "- M " + entry["project"] + "/" + entry["relative"] for entry in files)
        final += "\n\nVerification: actual SVN status checked; MS932/CRLF and UTF-8/LF preserved."
        answer = {"id": "answer-" + turn["id"], "type": "agentMessage", "phase": "final_answer", "text": final}
        notify("item/agentMessage/delta", {"turnId": turn["id"], "itemId": answer["id"], "delta": final})
        notify("item/completed", {"turnId": turn["id"], "item": answer})
        complete = {**turn, "status": "completed", "items": [*turn["items"], completed, answer]}
        save_turn(complete)
        notify("turn/completed", {"turn": {"id": turn["id"], "status": "completed", "items": []}})
    except Exception as error:
        (ROOT / "fixture-error.txt").write_text(repr(error))
        notify("turn/completed", {"turn": {"id": turn["id"], "status": "failed", "items": [],
                                              "error": {"message": str(error)}}})


for line in sys.stdin:
    request = json.loads(line)
    method = request.get("method")
    params = request.get("params", {})
    if "id" not in request:
        continue
    with (ROOT / "rpc-methods.txt").open("a") as trace:
        trace.write(str(os.getpid()) + " " + str(method) + "\n")
    try:
        if method == "initialize":
            result(request, {"userAgent": "native-large-fixture", "codexHome": str(ROOT / "codex-home"),
                             "platformFamily": "unix", "platformOs": "linux"})
        elif method == "account/read":
            result(request, {"account": {"type": "apiKey"}, "requiresOpenaiAuth": False})
        elif method == "account/rateLimits/read":
            result(request, {"rateLimits": {"primary": {"usedPercent": 0, "windowDurationMins": 300},
                                             "secondary": {"usedPercent": 0, "windowDurationMins": 10080}}})
        elif method == "model/list":
            result(request, {"data": [{"model": "native-fixture", "displayName": "Local command-only fixture",
                                       "hidden": False, "defaultReasoningEffort": "medium",
                                       "supportedReasoningEfforts": ["low", "medium", "high"]}], "nextCursor": None})
        elif method == "thread/list":
            result(request, {"data": [snapshot()] if saved_turns() else [], "nextCursor": None})
        elif method in {"thread/start", "thread/resume"}:
            result(request, {"thread": snapshot(), "model": "native-fixture", "reasoningEffort": "medium",
                             "cwd": CONFIG["workspace"], "approvalPolicy": "never", "sandbox": {"type": "workspaceWrite"}})
        elif method == "thread/read":
            result(request, {"thread": snapshot()})
        elif method == "thread/turns/list":
            turns = saved_turns()
            if params.get("sortDirection") == "desc":
                turns.reverse()
            result(request, {"data": turns, "nextCursor": None})
        elif method == "thread/items/list":
            result(request, {"data": [], "nextCursor": None})
        elif method == "turn/start":
            prompt = "\n".join(part.get("text", "") for part in params.get("input", []))
            turn_id = "native-large-B" if "Large request B:" in prompt else "native-large-A"
            turn = {"id": turn_id, "status": "inProgress", "itemsView": "full", "items": [
                {"id": "user-" + turn_id, "type": "userMessage", "content": [{"type": "text", "text": prompt}]}]}
            save_turn(turn)
            notify("turn/started", {"turn": turn})
            result(request, {"turn": turn})
            threading.Thread(target=execute_turn, args=(turn,), daemon=True).start()
        elif method in {"thread/name/set", "thread/settings/update", "turn/settings/update", "turn/interrupt"}:
            result(request, {})
        else:
            send({"id": request["id"], "error": {"code": -32601, "message": "Unexpected fixture method: " + str(method)}})
    except Exception as error:
        send({"id": request["id"], "error": {"code": -32603, "message": str(error)}})
