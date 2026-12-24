#!/usr/bin/env python3
"""Verify 49 comparisons after scanning 80 MiB of unchanged selected-project text.

Requires JDK 21, Linux Eclipse SDK, X display, svn and svnadmin. Creates an
isolated SVN repository and two working-copy projects outside the Eclipse
workspace. Runs the actual Workbench twice to verify persisted comparisons.
The local App Server fixture executes real child processes and never supplies
fileChange items or turn diffs. No product source is transformed or substituted.
Checks the SWT transcript only (the test turns the WebView off itself); the WebView
is covered by verify-native-web-transcript.py. Needs a window manager on the display.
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
import shlex

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--eclipse", required=True, type=Path)
parser.add_argument("--p2", required=True, type=Path)
parser.add_argument("--output", required=True, type=Path)
parser.add_argument("--display", default=os.environ.get("DISPLAY", ""))
parser.add_argument("--svn", default=shutil.which("svn"))
parser.add_argument("--svnadmin", default=shutil.which("svnadmin"))
args = parser.parse_args()
if not args.display or not args.svn or not args.svnadmin:
    parser.error("An X display, svn and svnadmin are required.")
args.output.mkdir(parents=True, exist_ok=True)
output = args.output.resolve()
run = Path(tempfile.mkdtemp(prefix="codex-native-large-"))
runtime = run / "eclipse"
workspace = run / "workspace"
state = run / "state"
seed = run / "svn-seed"
repository = run / "svn-repository"
checkout = run / "external-working-copy"
state.mkdir()
workspace.mkdir()
files = []
# Canonically ordered project roots make the old text-budget bug deterministic:
# every unchanged bulk file is scanned before the changed source project.
bulk_project = "A_UnchangedBulk"
source_project = "Z_SourceChanges"
bulk_files = 80
bulk_file_bytes = 1024 * 1024
bulk_line = b"unchanged baseline text must not consume the comparison memory allowance\n"
bulk_content = (bulk_line * (bulk_file_bytes // len(bulk_line) + 1))[:bulk_file_bytes]
for index in range(bulk_files):
    path = seed / bulk_project / "fixtures" / f"unchanged-{index:03}.txt"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(bulk_content)
sources = [(source_project, f"src/main/java/fixture/Command{index:02}.java", "MS932")
           for index in range(35)]
sources += [(source_project, f"src/main/resources/messages_{index:02}.properties", "UTF-8")
            for index in range(14)]
for index, (project, relative, encoding) in enumerate(sources):
    newline = "\r\n" if encoding == "MS932" else "\n"
    def contents(stage):
        if relative.endswith(".java"):
            return newline.join(["package fixture;", "// 日本語の変更前後を保持",
                                 "final class " + Path(relative).stem + " {",
                                 '    static final String VALUE = "' + stage + ' value ' + str(index) + '";',
                                 "}", ""])
        return newline.join(["# 日本語リソース", "value=" + stage + " value " + str(index), ""])
    before = contents("before")
    after_a = contents("after A")
    after_b = contents("after B")
    path = seed / project / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(before.encode(encoding))
    files.append({"project": project, "relative": relative, "path": str(checkout / project / relative),
                  "encoding": encoding, "before": before, "afterA": after_a, "afterB": after_b})
(seed / source_project / "untouched-local.txt").write_text("repository base\n")
for command in [[args.svnadmin, "create", str(repository)],
                [args.svn, "import", str(seed), repository.as_uri(), "-m", "Native regression base", "--non-interactive"],
                [args.svn, "checkout", repository.as_uri(), str(checkout), "--non-interactive"]]:
    subprocess.run(command, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
(checkout / source_project / "untouched-local.txt").write_text("pre-existing local change\n")
baseline_status = subprocess.run([args.svn, "status", str(checkout)], check=True, stdout=subprocess.PIPE).stdout
(output / "svn-status-before.txt").write_bytes(baseline_status)
projects = [{"name": name, "path": str(checkout / name)} for name in [bulk_project, source_project]]
config = {"workspace": str(workspace), "checkout": str(checkout), "svn": str(Path(args.svn).resolve()),
          "projects": projects, "files": files, "sourceProject": source_project,
          "bulkProject": bulk_project, "bulkFiles": bulk_files, "bulkFileBytes": bulk_file_bytes,
          "bulkTotalBytes": bulk_files * bulk_file_bytes,
          "bulkFileSha256": hashlib.sha256(bulk_content).hexdigest()}
(state / "config.json").write_text(json.dumps(config, ensure_ascii=False))
fixture = ROOT / "standalone/native/mock-native-large-project-server.py"
source = ROOT / "standalone/native/NativeLargeProjectChangesAcceptance.java"
helper = ROOT / "standalone/native/jp/updateit/editroom/mcchappy/ui/NativeInlineDiffLinks.java"
server = run / "native-codex"
server.write_text("#!/bin/sh\nexec " + shlex.quote(shutil.which("python3")) + " " + shlex.quote(str(fixture)) + ' "$@"\n')
server.chmod(0o755)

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
compiled = subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-cp", classpath,
                           "-d", str(classes), str(source), str(helper)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
(output / "native-compile.txt").write_text(compiled.stdout)
if compiled.returncode:
    print(compiled.stdout)
    raise SystemExit(compiled.returncode)
fragment = runtime / "plugins/jp.updateit.editroom.mcchappy.nativelargechecks_1.0.0.jar"
with zipfile.ZipFile(fragment, "w", zipfile.ZIP_DEFLATED) as archive:
    archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nBundle-ManifestVersion: 2\n"
                     "Bundle-SymbolicName: jp.updateit.editroom.mcchappy.nativelargechecks;singleton:=true\nBundle-Version: 1.0.0\n"
                     "Fragment-Host: jp.updateit.editroom.mcchappy.ui\nRequire-Bundle: org.eclipse.equinox.app\n"
                     "Bundle-RequiredExecutionEnvironment: JavaSE-21\n\n")
    archive.writestr("fragment.xml", '<fragment><extension point="org.eclipse.core.runtime.applications" id="largeAcceptance">'
                     '<application thread="main"><run class="jp.updateit.editroom.mcchappy.ui.NativeLargeProjectChangesAcceptance"/></application>'
                     '</extension><extension point="org.eclipse.ui.perspectives"><perspective '
                     'id="jp.updateit.editroom.mcchappy.nativelargechecks.perspective" name="Native large-project verification" '
                     'class="jp.updateit.editroom.mcchappy.ui.NativeLargeProjectChangesAcceptance$Perspective"/></extension></fragment>')
    for path in classes.rglob("*.class"):
        archive.write(path, path.relative_to(classes).as_posix())
info += "jp.updateit.editroom.mcchappy.nativelargechecks,1.0.0,plugins/" + fragment.name + ",4,false\n"
bundles_info.write_text(info)
launcher = next((runtime / "plugins").glob("org.eclipse.equinox.launcher_*.jar"))
environment = os.environ.copy()
environment.update({"DISPLAY": args.display, "GDK_BACKEND": "x11", "CODEX_NATIVE_STATE_DIR": str(state)})
command = ["java", "-Xmx768m", "-Djava.awt.headless=false", "-Dorg.eclipse.swt.browser.DefaultType=mozilla",
           "-Dcodex.native.state=" + str(state), "-Dcodex.native.executable=" + str(server)]
launcher_args = ["-jar", str(launcher), "-install", str(runtime), "-configuration", str(runtime / "configuration"),
                 "-data", str(workspace), "-application", "jp.updateit.editroom.mcchappy.ui.largeAcceptance", "-nosplash", "-consoleLog", "-clean"]
(output / "native-inputs.json").write_text(json.dumps({"p2": str(args.p2.resolve()),
    "p2_sha256": hashlib.sha256(args.p2.read_bytes()).hexdigest(), "bundles": manifest_records,
    "test_source_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
    "helper_source_sha256": hashlib.sha256(helper.read_bytes()).hexdigest(),
    "fixture_source_sha256": hashlib.sha256(fixture.read_bytes()).hexdigest(),
    "runner_source_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
    "temporary_run": str(run), "projects": projects,
    "fixture": {"unchanged_text_bytes": bulk_files * bulk_file_bytes,
                "unchanged_file_count": bulk_files, "changed_file_count": len(files),
                "per_file_bulk_bytes": bulk_file_bytes, "bulk_file_sha256": hashlib.sha256(bulk_content).hexdigest(),
                "root_order": [bulk_project, source_project]},
    "command": command + launcher_args}, indent=2) + "\n")
print("Native 80 MiB / 49 edits Workbench run: " + str(run), flush=True)
codes = []
phase_summaries = []
for phase in ["session", "restored"]:
    destination = output / phase
    destination.mkdir(exist_ok=True)
    try:
        with (destination / "native-console.txt").open("w") as log:
            result = subprocess.run(command + ["-Dcodex.native.phase=" + phase, "-Dcodex.native.output=" + str(destination)]
                                    + launcher_args, env=environment, stdout=log, stderr=subprocess.STDOUT, timeout=240)
        code = result.returncode
    except subprocess.TimeoutExpired:
        code = 124
    codes.append(code)
    (destination / "native.exit").write_text(str(code) + "\n")
    record = destination / "native-results.txt"
    text = record.read_text() if record.exists() else ""
    phase_summaries.append({"phase": phase, "exit": code,
                            **{label.lower(): sum(line.startswith(label + " ") for line in text.splitlines())
                               for label in ["PASS", "FAIL", "FATAL", "SKIP"]}})
    print(text if text else (destination / "native-console.txt").read_text(errors="replace")[-10000:], flush=True)
    print("Native " + phase + " Workbench exit: " + str(code), flush=True)
for path in state.iterdir():
    if path.name in {"emitted-events.jsonl", "rpc-methods.txt", "fixture-error.txt"} or path.name.endswith("-svn-status.txt"):
        shutil.copy2(path, output / path.name)
event_file = state / "emitted-events.jsonl"
if event_file.exists():
    events = [json.loads(line) for line in event_file.read_text().splitlines()]
    assert all(event["method"] not in {"turn/diff/updated", "item/fileChange/patchUpdated"}
               and event["params"].get("item", {}).get("type") != "fileChange" for event in events)
else:
    print("No command notifications recorded: the Workbench did not reach the test scenario.", flush=True)
    codes.append(1)
(output / "native.exit").write_text(str(max(codes)) + "\n")
(output / "native-summary.json").write_text(json.dumps({"phases": phase_summaries,
    "exit": max(codes), "fixture": {"unchanged_text_bytes": bulk_files * bulk_file_bytes,
                                   "changed_files": len(files)},
    "p2_sha256": hashlib.sha256(args.p2.read_bytes()).hexdigest()}, indent=2) + "\n")
raise SystemExit(max(codes))
