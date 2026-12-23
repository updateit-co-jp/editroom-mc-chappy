#!/usr/bin/env python3
"""Run the actual packaged plug-ins in an isolated Eclipse SDK Workbench.

Requires JDK 21, a Linux Eclipse SDK, and a running X display. The only fake is
the local JSON-RPC server (no model or credentials). Product bundles are read
directly from the supplied p2 archive, and no product source is transformed.
"""
from pathlib import Path
import argparse
import hashlib
import io
import json
import os
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--eclipse", required=True, type=Path)
parser.add_argument("--p2", required=True, type=Path)
parser.add_argument("--output", required=True, type=Path)
parser.add_argument("--display", default=os.environ.get("DISPLAY", ""))
args = parser.parse_args()
if not args.display:
    parser.error("A native X display is required (--display or DISPLAY).")
args.output.mkdir(parents=True, exist_ok=True)
output = args.output.resolve()
for previous in [*output.glob("native-*"), output / "native.exit", output / "rpc-methods.txt"]:
    if previous.is_file():
        previous.unlink()
run = Path(tempfile.mkdtemp(prefix="codex-native-workbench-"))
runtime = run / "eclipse"
workspace = run / "workspace"
state = run / "state"
state.mkdir()
project = workspace / "NativeProject"
(project / "src").mkdir(parents=True)
(project / "src/sample.txt").write_text("first line\nrequest A value\n")
(project / "src/more/files").mkdir(parents=True)
(project / "src/more/files/sample.txt").write_text("created by request A\n")
turn_a = {"id": "native-turn-A", "status": "completed", "itemsView": "full", "items": [
    {"id": "native-user-A", "type": "userMessage", "content": [{"type": "text", "text": "Native request A: update sample and add a file"}]},
    {"id": "native-edit-A", "type": "fileChange", "status": "completed", "changes": [
        {"path": str(project / "src/sample.txt"), "kind": {"type": "update"},
         "diff": "--- a/src/sample.txt\n+++ b/src/sample.txt\n@@ -1,2 +1,2 @@\n first line\n-initial value\n+request A value\n"},
        {"path": str(project / "src/more/files/sample.txt"), "kind": {"type": "add"}, "diff": "created by request A\n"}]},
    {"id": "native-answer-A", "type": "agentMessage", "phase": "final_answer",
     "text": "Request A updated sample.txt and created another sample.txt. Its file metadata arrives on a later history page."}
]}
(state / "config.json").write_text(json.dumps({"project": str(project), "turnA": turn_a}))
server = run / "native-codex"
server.write_text("#!/bin/sh\nexec " + __import__("shlex").quote(shutil.which("python3")) + " "
                  + __import__("shlex").quote(str(ROOT / "standalone/native/mock-native-server.py")) + ' "$@"\n')
server.chmod(0o755)

# Copy the SDK: neither the user's installation nor the shared SDK is modified.
shutil.copytree(args.eclipse, runtime)
bundles_info = runtime / "configuration/org.eclipse.equinox.simpleconfigurator/bundles.info"
info = bundles_info.read_text()
manifest_records = []
with zipfile.ZipFile(args.p2) as archive:
    if archive.testzip() is not None:
        raise SystemExit("Corrupt p2 input")
    for name in archive.namelist():
        if not name.startswith("plugins/") or not name.endswith(".jar"):
            continue
        content = archive.read(name)
        target = runtime / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)
        with zipfile.ZipFile(io.BytesIO(content)) as bundle:
            manifest = bundle.read("META-INF/MANIFEST.MF").decode().replace("\r\n ", "").replace("\n ", "")
        fields = dict(line.split(": ", 1) for line in manifest.splitlines() if ": " in line)
        symbolic = fields["Bundle-SymbolicName"].split(";")[0]
        version = fields["Bundle-Version"]
        info += f"{symbolic},{version},{name},4,false\n"
        manifest_records.append({"bundle": symbolic, "version": version, "sha256": hashlib.sha256(content).hexdigest()})

classes = run / "test-classes"
classes.mkdir()
classpath = os.pathsep.join(str(path) for path in (runtime / "plugins").glob("*.jar"))
compile_result = subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-cp", classpath,
                                 "-d", str(classes), str(ROOT / "standalone/native/NativeChangedFilesAcceptance.java")],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
(output / "native-compile.txt").write_text(compile_result.stdout)
if compile_result.returncode:
    print(compile_result.stdout)
    raise SystemExit(compile_result.returncode)
fragment = runtime / "plugins/jp.updateit.editroom.mcchappy.nativechecks_1.0.0.jar"
with zipfile.ZipFile(fragment, "w", zipfile.ZIP_DEFLATED) as archive:
    archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nBundle-ManifestVersion: 2\n"
                     "Bundle-SymbolicName: jp.updateit.editroom.mcchappy.nativechecks;singleton:=true\nBundle-Version: 1.0.0\n"
                     "Fragment-Host: jp.updateit.editroom.mcchappy.ui\nRequire-Bundle: org.eclipse.equinox.app\n"
                     "Bundle-RequiredExecutionEnvironment: JavaSE-21\n\n")
    archive.writestr("fragment.xml", '<fragment><extension point="org.eclipse.core.runtime.applications" id="acceptance">'
                     '<application thread="main"><run class="jp.updateit.editroom.mcchappy.ui.NativeChangedFilesAcceptance"/></application>'
                     '</extension><extension point="org.eclipse.ui.perspectives"><perspective '
                     'id="jp.updateit.editroom.mcchappy.nativechecks.perspective" name="Native verification" '
                     'class="jp.updateit.editroom.mcchappy.ui.NativeChangedFilesAcceptance$Perspective"/></extension></fragment>')
    for path in classes.rglob("*.class"):
        archive.write(path, path.relative_to(classes).as_posix())
info += "jp.updateit.editroom.mcchappy.nativechecks,1.0.0,plugins/" + fragment.name + ",4,false\n"
bundles_info.write_text(info)
launcher = next((runtime / "plugins").glob("org.eclipse.equinox.launcher_*.jar"))
environment = os.environ.copy()
environment["DISPLAY"] = args.display
environment["GDK_BACKEND"] = "x11"
environment["CODEX_NATIVE_STATE_DIR"] = str(state)
command = ["java", "-Xmx768m", "-Djava.awt.headless=false", "-Dorg.eclipse.swt.browser.DefaultType=mozilla",
           "-Dcodex.native.output=" + str(output), "-Dcodex.native.state=" + str(state),
           "-Dcodex.native.executable=" + str(server), "-Dcodex.native.project=" + str(project),
           "-jar", str(launcher), "-install", str(runtime), "-configuration", str(runtime / "configuration"),
           "-data", str(workspace), "-application", "jp.updateit.editroom.mcchappy.ui.acceptance", "-nosplash", "-consoleLog", "-clean"]
(output / "native-inputs.json").write_text(json.dumps({"p2": str(args.p2.resolve()),
    "p2_sha256": hashlib.sha256(args.p2.read_bytes()).hexdigest(), "bundles": manifest_records,
    "test_source_sha256": hashlib.sha256((ROOT / "standalone/native/NativeChangedFilesAcceptance.java").read_bytes()).hexdigest(),
    "fixture_source_sha256": hashlib.sha256((ROOT / "standalone/native/mock-native-server.py").read_bytes()).hexdigest(),
    "temporary_run": str(run), "command": command}, indent=2) + "\n")
print("Native Workbench run: " + str(run), flush=True)
try:
    with (output / "native-console.txt").open("w") as log:
        result = subprocess.run(command, env=environment, stdout=log, stderr=subprocess.STDOUT, timeout=240)
    code = result.returncode
except subprocess.TimeoutExpired:
    code = 124
(output / "native.exit").write_text(str(code) + "\n")
for name in ["rpc-methods.txt"]:
    if (state / name).exists():
        shutil.copy2(state / name, output / name)
record = output / "native-results.txt"
if record.exists():
    print(record.read_text(), flush=True)
else:
    print((output / "native-console.txt").read_text(errors="replace")[-10000:])
print("Native Workbench exit: " + str(code), flush=True)
raise SystemExit(code)
