#!/usr/bin/env python3
"""Run the real coordinator with its change tracker and no attached native View.

Requires verify-core.sh, verify-ui-runtime.sh and verify-file-review.sh first.
--baseline-root points at a verified baseline checkout to show the closed-View gap.
"""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument("--baseline-root", type=Path)
args = parser.parse_args()
source_root = args.baseline_root or ROOT
review_builds = [source_root / path / "classes" for path in (".file-review-build", ".change-history-ui-build")]
review_marker = "jp/updateit/editroom/mcchappy/ui/FileChangeSupport.class"
review_classes = max((path for path in review_builds if (path / review_marker).is_file()),
                     key=lambda path: (path / review_marker).stat().st_mtime_ns)
classpath = os.pathsep.join(map(str, (source_root / ".ui-runtime-build/classes",
                                     review_classes, source_root / ".standalone-build/classes")))
sources = [ROOT / "standalone/smoke/ChangeTrackingLifecycleTestMain.java"]
if not args.baseline_root:
    # The UI prerequisite deliberately contains test doubles. Compile the
    # actual tracking and persistence classes together to avoid using them.
    production = ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui"
    sources.extend(production / name for name in (
        "CodexFileChangeTracker.java", "FileChangeSupport.java", "TurnChangeHistory.java",
        "HistoricalReviewStore.java", "WorkspaceChangeCapture.java"))
with tempfile.TemporaryDirectory(prefix="codex-tracker-lifecycle-") as output:
    subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
                    "-cp", classpath, "-d", output, *map(str, sources)], check=True)
    command = ["java", "-cp", output + os.pathsep + classpath,
               "jp.updateit.editroom.mcchappy.ui.ChangeTrackingLifecycleTestMain"]
    if args.baseline_root:
        command.append("--baseline")
    subprocess.run(command, check=True)
