#!/usr/bin/env python3
"""Run the same scratch workspace in two real Linux Eclipse + Codex processes.

Supply an Eclipse 4.36 SDK, JDK 21, an X display, and an
unmodified native Codex CLI package (--codex). No account, remote model or
existing conversation data is used. The loopback Responses fixture requests
only fixed commands which print test strings. Use --expect web with WebKitGTK
4.1 to exercise WebView instead of SWT. Run from the checkout, e.g.

xvfb-run -a dbus-run-session -- python3 tools/verify-native-activity-restart.py \
    --eclipse /path/to/eclipse --codex /path/to/bin/codex

Add --continuity for a single Workbench session with five consecutive turns.
The fixture checks the actual Responses input, not just thread IDs or visible text.
This mode never emits tool calls or performs the synthetic editing request.
"""
import argparse
import io
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tempfile
import threading
import time
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from validate_p2_archive import ROOT, built_archive, validate

HOST = "jp.updateit.editroom.mcchappy.ui"
TEST = "jp.updateit.editroom.mcchappy.restart"
CLASS = "NativeActivityRestartAcceptance"


def shell(key, command):
    return {"type": "function_call", "name": "exec_command", "id": "fc-" + key,
            "call_id": key, "arguments": json.dumps({"cmd": command, "login": False})}


class Responses(BaseHTTPRequestHandler):
    """Return deterministic tool calls; Codex itself executes and persists them."""

    def do_POST(self):
        if self.path != "/v1/responses":
            self.send_error(404)
            return
        payload = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        self.server.calls += 1
        index = self.server.calls
        if self.server.continuity:
            # Each marker must occur once, under the right role, in conversation order.
            markers = (("user", "FIRST-n8m5"), ("assistant", "BLOCKED-h3z7"),
                       ("user", "SECOND-k0p8"), ("assistant", "Continued successfully"),
                       ("user", "THIRD-d7q1"), ("assistant", "Reselected successfully"),
                       ("user", "FOURTH-w8c4"), ("assistant", "Restored successfully"),
                       ("user", "FIFTH-f4r3"))
            seen = []
            for item in json.loads(payload)["input"]:
                content = json.dumps(item.get("content"))
                for _, marker in markers:
                    seen.extend([(item.get("role"), marker)] * content.count(marker))
            expected = markers[-1:] if index == 5 else markers[:2 * index - 1]
            print(f"model request {index}: {seen}", flush=True)
            reply = {1: "RestartProject: editable text files 6. BLOCKED-h3z7",
                     2: "Continued successfully", 3: "Reselected successfully",
                     4: "Restored successfully", 5: "New context"}
            text = reply[index] if index in reply and tuple(seen) == expected else "Context mismatch"
            items = [{"type": "message", "id": f"answer-{index}", "role": "assistant",
                      "content": [{"type": "output_text", "text": text}]}]
        elif index == 1:
            # Overlap two commands. Compare to observed order, not request order.
            items = [shell("a", "sleep 1; printf 'FIRST%s' '-RESULT'"),
                     shell("b", "echo REPEATED")]
        elif index == 2:
            items = [shell("c", "echo REPEATED")]
        elif index == 3:
            items = [{"type": "web_search_call", "id": "d", "status": "completed",
                      "action": {"type": "search", "query": "synthetic search"}},
                     {"type": "message", "id": "answer", "role": "assistant",
                      "content": [{"type": "output_text", "text": "Synthetic answer"}]}]
        else:
            self.send_error(409)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Connection", "close")
        self.end_headers()

        def emit(kind, **payload):
            data = json.dumps(dict(type=kind, **payload))
            self.wfile.write(f"event: {kind}\ndata: {data}\n\n".encode())
            self.wfile.flush()

        response = {"id": f"response-{index}", "object": "response"}
        emit("response.created", response={**response, "status": "in_progress"})
        for i, item in enumerate(items):
            if index == 1 and i:
                time.sleep(0.2)
            emit("response.output_item.added", output_index=i, item=item)
            emit("response.output_item.done", output_index=i, item=item)
        emit("response.completed", response={**response, "status": "completed", "output": items})


def install(runtime, archive, scratch):
    config = runtime / "configuration/org.eclipse.equinox.simpleconfigurator/bundles.info"
    info = config.read_text()
    with zipfile.ZipFile(archive) as packages:
        for name in packages.namelist():
            if not name.startswith("plugins/") or not name.endswith(".jar"):
                continue
            content = packages.read(name)
            with zipfile.ZipFile(io.BytesIO(content)) as bundle:
                manifest = bundle.read("META-INF/MANIFEST.MF").replace(b"\r\n ", b"").decode()
            fields = dict(s.split(": ", 1) for s in manifest.splitlines() if ": " in s)
            symbolic = fields["Bundle-SymbolicName"].split(";")[0]
            if symbolic + "," in info:
                raise ValueError("Use a clean Eclipse SDK")
            target = runtime / "plugins" / Path(name).name
            target.write_bytes(content)
            info += f"{symbolic},{fields['Bundle-Version']},plugins/{target.name},4,false\n"
    classes = scratch / "classes"
    classes.mkdir()
    subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-cp", str(runtime / "plugins/*"),
                    "-d", str(classes), str(ROOT / f"standalone/native/{CLASS}.java")], check=True, timeout=60)
    fragment = runtime / f"plugins/{TEST}_1.0.0.jar"
    with zipfile.ZipFile(fragment, "w", zipfile.ZIP_DEFLATED) as jar:
        jar.writestr("META-INF/MANIFEST.MF",
                     "Manifest-Version: 1.0\nBundle-ManifestVersion: 2\n"
                     f"Bundle-SymbolicName: {TEST};singleton:=true\nBundle-Version: 1.0.0\n"
                     f"Fragment-Host: {HOST}\nRequire-Bundle: org.eclipse.equinox.app\n"
                     "Bundle-RequiredExecutionEnvironment: JavaSE-21\n\n")
        jar.writestr("fragment.xml",
                     '<fragment><extension point="org.eclipse.core.runtime.applications" id="restart">'
                     f'<application thread="main"><run class="{HOST}.{CLASS}"/></application></extension>'
                     '<extension point="org.eclipse.ui.perspectives">'
                     f'<perspective id="{TEST}.perspective" name="Restart" class="{HOST}.{CLASS}$Perspective"/>'
                     '</extension></fragment>')
        for path in classes.rglob("*.class"):
            jar.write(path, path.relative_to(classes).as_posix())
    config.write_text(info + f"{TEST},1.0.0,plugins/{fragment.name},4,false\n")


def run(args, server, temp):
    runtime = temp / "eclipse"
    shutil.copytree(args.eclipse, runtime)
    install(runtime, args.p2, temp)
    cli = args.codex.resolve(strict=True)
    launcher = next((runtime / "plugins").glob("org.eclipse.equinox.launcher_*.jar"))
    home = temp / "home"
    codex = home / ".codex"
    codex.mkdir(parents=True)
    workspace = temp / "workspace"
    (codex / "config.toml").write_text(f"""
model = "gpt-5.4"
model_provider = "fixture"
check_for_update_on_startup = false
[model_providers.fixture]
name = "Fixture"
base_url = "http://127.0.0.1:{server.server_port}/v1"
wire_api = "responses"
requires_openai_auth = false
[analytics]
enabled = false
[features]
shell_snapshot = false
[projects.{json.dumps(str(workspace))}]
trust_level = "trusted"
""")
    env = {k: v for k, v in os.environ.items() if k in (
        "PATH", "JAVA_HOME", "LANG", "DISPLAY", "XAUTHORITY", "DBUS_SESSION_BUS_ADDRESS",
        "LD_LIBRARY_PATH", "XDG_DATA_DIRS", "XDG_RUNTIME_DIR", "GST_PLUGIN_PATH",
        "WEBKIT_INJECTED_BUNDLE_PATH", "WEBKIT_DISABLE_DMABUF_RENDERER")}
    (temp / "tmp").mkdir()
    env.update(HOME=str(home), CODEX_HOME=str(codex), TMPDIR=str(temp / "tmp"), GDK_BACKEND="x11",
               HTTPS_PROXY="http://127.0.0.1:1", HTTP_PROXY="http://127.0.0.1:1", NO_PROXY="127.0.0.1")
    subprocess.run([cli, "--version"], cwd=temp, env=env, check=True)
    executable = temp / "codex"
    # Record the process actually launched by Eclipse, then replace this wrapper
    # with the requested CLI. Only app-server invocations count, not --version.
    for phase in (("continuity",) if args.continuity else ("live", "restore")):
        pids = temp / f"pids-{phase}"
        executable.write_text("#!/bin/sh\n"
                              'for arg in "$@"; do if [ "$arg" = app-server ]; then '
                              f'echo $$ >> {shlex.quote(str(pids))}; break; fi; done\n'
                              f'exec {shlex.quote(str(cli))} "$@"\n')
        executable.chmod(0o700)
        command = ["java", "-Xmx768m", f"-Duser.home={home}", f"-Djava.io.tmpdir={temp}",
                   f"-Dprobe.expect={args.expect}", f"-Dprobe.state={temp}", f"-Dprobe.cli={executable}", f"-Dprobe.phase={phase}",
                   "-jar", launcher, "-install", runtime, "-configuration", runtime / "configuration",
                   "-data", workspace, "-application", HOST + ".restart", "-nosplash", "-consoleLog", "-clean"]
        result = subprocess.run(command, env=env, cwd=temp, text=True, errors="replace",
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=120)
        print(result.stdout, flush=True)
        result.check_returncode()
        if not pids.is_file():
            raise AssertionError("Workbench never launched the app-server")
        for pid in set(map(int, pids.read_text().splitlines())):
            for _ in range(50):
                try:
                    os.kill(pid, 0)  # existence check only
                except ProcessLookupError:
                    break
                time.sleep(0.1)
            else:
                raise AssertionError("CLI still running after Eclipse exited")
        print(f"PASS {phase} Eclipse and app-server exited")
        if phase == "live":
            folder = workspace / ".metadata/.plugins/jp.updateit.editroom.mcchappy.ui/activity-v1"
            if not any(folder.glob("*.activity")):
                raise AssertionError("Missing supplemental history")
        if f"PASS activity {phase}" not in result.stdout or server.calls != (5 if args.continuity else 3):
            raise SystemExit(f"Unexpected {phase} outcome, model requests: {server.calls}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--continuity", action="store_true", help="Test successive Send requests at the model boundary")
    parser.add_argument("--eclipse", type=Path, required=True)
    parser.add_argument("--codex", type=Path, required=True)
    parser.add_argument("--expect", choices=("web", "swt"), default="swt")
    if not os.environ.get("DISPLAY"):
        parser.error("A running X display is required")
    parser.add_argument("--p2", type=Path, help="default: the update-site ZIP in dist/")
    args = parser.parse_args()
    args.p2 = args.p2 or built_archive("update-site")
    validate(args.p2)
    with tempfile.TemporaryDirectory(prefix="activity-restart-") as folder, \
            ThreadingHTTPServer(("127.0.0.1", 0), Responses) as server:
        server.continuity = args.continuity
        server.calls = 0
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            run(args, server, Path(folder).resolve())
        finally:
            server.shutdown()


if __name__ == "__main__":
    main()
