#!/usr/bin/env python3
"""Compile real comparison classes and run boundary regressions without Eclipse."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent.parent
SOURCE_ROOT = Path(os.environ.get("DIFF_CONTENT_AUDIT_SOURCE_ROOT", ROOT))
SOURCES = [
    SOURCE_ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/UnifiedDiffApplier.java",
    SOURCE_ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/HistoricalFileReview.java",
    SOURCE_ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnReviewComposer.java",
    ROOT / "standalone/smoke/DiffContentAuditTestMain.java",
]

with tempfile.TemporaryDirectory(prefix="codex-diff-content-audit-") as directory:
    compile_result = subprocess.run([
        "javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
        "-d", directory, *map(str, SOURCES),
    ], check=False)
    if compile_result.returncode:
        raise SystemExit(compile_result.returncode)
    result = subprocess.run([
        "java", "-cp", directory, "jp.updateit.editroom.mcchappy.ui.DiffContentAuditTestMain",
    ], check=False)
    raise SystemExit(result.returncode)
