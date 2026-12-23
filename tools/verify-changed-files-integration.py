#!/usr/bin/env python3
"""Exercise the real client, View change callbacks, index and comparison input.

Run after verify-change-history-ui.py. Only native widgets, the run identity,
and the separate control connection are doubled; production collection and
View methods are compiled verbatim. No model, credentials or user files used.
"""
from pathlib import Path
import importlib.util
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui"
spec = importlib.util.spec_from_file_location("view_extract", ROOT / "tools/verify-new-thread-send.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
source = (UI / "CodexView.java").read_text(encoding="utf-8")
methods = "\n\n".join(module.extract(source, signature) for signature in (
    "    private void showChangedFiles(", "    private void resetChangedFiles(",
    "    private void loadAllThreadChangedFiles(",
    "    private void openSelectedChangedFile(", "    public void onRunEvent(",
    "    public void onRunNotification(", "    private void presentRunNotification(",
    "    private void updateRunFileResults(", "    private void invalidateChangedFilesHistory(",
    "    public void onRunFinished(", "    private void uiForRun(",
))
template = (ROOT / "standalone/changes/ChangedFilesIntegrationHarness.java.in").read_text(encoding="utf-8")
classpath = os.pathsep.join(str(ROOT / path) for path in (
    ".change-history-ui-build/classes", ".standalone-build/classes"))
with tempfile.TemporaryDirectory(prefix="codex-changes-integration-") as tmp:
    java = Path(tmp) / "ChangedFilesIntegrationHarness.java"
    java.write_text(template.replace("    // __VIEW_METHODS__", methods), encoding="utf-8")
    identities = []
    for name in ("CodexTurnCoordinator", "RunEventJournal"):
        target = Path(tmp) / (name + ".java")
        target.write_text((ROOT / "standalone/changes" / (name + ".java.in")).read_text(encoding="utf-8"), encoding="utf-8")
        identities.append(str(target))
    subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
                    "-cp", classpath, "-d", tmp, str(java), *identities,
                    str(UI / "CodexFileChangeTracker.java"), str(UI / "PreferenceConstants.java")], check=True)
    subprocess.run(["java", "-cp", tmp + os.pathsep + classpath,
                    "jp.updateit.editroom.mcchappy.ui.ChangedFilesIntegrationHarness",
                    str(ROOT / "standalone/changes/mock-changes-server.py")], check=True)
