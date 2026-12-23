#!/usr/bin/env python3
"""Fresh-source service/dispatcher/history regression tests; JDK 21, no native UI.

The service, dispatcher, parser and history are the actual production sources.
Only Eclipse platform services/widgets and the plugin singleton are substitutes.
Use --source-root to run the SAME checks against an older release's sources.
No .class file or copied application method is reused from another build.
"""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile


UI_SOURCES = """
WorkspaceFileOpenPolicy PreferenceConstants ExecutionSettingsPolicy PreferenceMigrations
CodexExecutableNotFoundException CodexExecutableResolver ContextModeRuntime SwtUiScheduler
BoundedTextAccumulator AuxiliaryTableRows CodexStderrSummary NotificationDispatcher
BoundedTaskDispatcher CodexUiService RunEventJournal CodexTurnCoordinator WorkspaceRefreshPlanner
MultipleAgentCoordinator MultipleAgentSettings TeamTools TeamPrompts
BackgroundEclipseToolCalls EclipseToolRegistry TurnLatencyTracker TurnActivityTracker
TurnTimingStore ThreadSettingsStore PlanHandoff RequestUserInputSupport
CodexCompareEditorInput HistoricalFileReview HistoricalReviewStore HistoricalChangeReference
TurnReviewComposer TurnChangeHistory FileChangeSupport
""".split()


def main():
    root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=root)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--case", action="append", default=[])
    parser.add_argument("--existing-dispatcher", action="store_true")
    args = parser.parse_args()
    source_root = args.source_root.resolve()
    java_home = args.java_home or (Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    suffix = ".exe" if os.name == "nt" else ""
    java = str(java_home / "bin" / ("java" + suffix)) if java_home else shutil.which("java")
    javac = str(java_home / "bin" / ("javac" + suffix)) if java_home else shutil.which("javac")
    if not java or not javac:
        parser.error("A JDK 21 is required; set JAVA_HOME or pass --java-home")
    print("Production source root:", source_root, flush=True)
    subprocess.run([java, "-version"], check=True)
    with tempfile.TemporaryDirectory(prefix="codex-transport-integrity-") as temp:
        temp = Path(temp)
        stubs = temp / "platform-stubs"
        classes = temp / "classes"
        classes.mkdir()
        # These are platform fixtures, not extracted production implementations.
        pattern = r'cat > "\$STUBS/([^"\n]+)" <<\'JAVA\'\n(.*?)\nJAVA'
        fixtures = {}
        for script in ("verify-file-review.sh", "verify-ui-runtime.sh"):
            for relative, contents in re.findall(pattern, (root / "tools" / script).read_text(), re.S):
                fixtures[relative] = contents
        # Full FileChangeSupport is compiled below, not the UI-runtime-only double.
        fixtures.pop("jp/updateit/editroom/mcchappy/ui/FileChangeSupport.java", None)
        plugin = "jp/updateit/editroom/mcchappy/ui/CodexPlugin.java"
        fixtures[plugin] = fixtures[plugin].replace("    static CodexPlugin requireDefault()", """
    static final String PLUGIN_ID = "transport-integrity-test";
    static CodexPlugin getDefault() { return INSTANCE; }
    Log getLog() { return new Log(); }
    static final class Log { void log(org.eclipse.core.runtime.IStatus status) { } }
    static CodexPlugin requireDefault()""")
        for relative, contents in fixtures.items():
            destination = stubs / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_text(contents + "\n", encoding="utf-8")
        sources = sorted((source_root / "plugins/jp.updateit.editroom.mcchappy.core/src").rglob("*.java"))
        ui = source_root / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui"
        sources += [ui / (name + ".java") for name in UI_SOURCES]
        for dependency in ("WorkspaceChangeCapture", "SvnCallRegistry", "SvnToolCalls", "TeamTurnLink", "ThreadPropertyFile"):
            implementation = ui / (dependency + ".java")
            if implementation.is_file():
                sources.append(implementation)
        digest = hashlib.sha256()
        for source in sources:
            digest.update(str(source.relative_to(source_root)).encode("utf-8"))
            digest.update(source.read_bytes())
        print(f"Fresh compile: {len(sources)} actual production sources; combined SHA-256 {digest.hexdigest()}", flush=True)
        for name in ("CodexUiService", "NotificationDispatcher", "FileChangeSupport", "TurnChangeHistory"):
            print(name + ".java SHA-256 " + hashlib.sha256((ui / (name + ".java")).read_bytes()).hexdigest(), flush=True)
        sources += sorted(stubs.rglob("*.java"))
        sources.append(root / "standalone/smoke/TransportNotificationIntegrityTestMain.java")
        if args.existing_dispatcher:
            sources.append(root / "standalone/smoke/NotificationDispatcherTestMain.java")
        # javac argument files also work under the Windows command-line limit.
        compile_args = ["--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror", "-d", classes.as_posix()]
        compile_args += [source.as_posix() for source in sources]
        arguments = temp / "javac-args.txt"
        arguments.write_text("\n".join('"' + value.replace('\\', '\\\\').replace('"', '\\"') + '"' for value in compile_args), encoding="utf-8")
        subprocess.run([javac, "@" + str(arguments)], check=True)
        result = subprocess.run([java, "-cp", str(classes), "jp.updateit.editroom.mcchappy.ui.TransportNotificationIntegrityTestMain"] + args.case)
        if result.returncode:
            return result.returncode
        if args.existing_dispatcher:
            return subprocess.run([java, "-cp", str(classes), "jp.updateit.editroom.mcchappy.ui.NotificationDispatcherTestMain"]).returncode
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
