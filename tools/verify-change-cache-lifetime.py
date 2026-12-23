#!/usr/bin/env python3
"""Compile real cache/history code, using the shared Eclipse boundary test doubles.

Set CHANGE_CACHE_SOURCE_ROOT to a released source tree for the same old/new probe.
Every assertion still runs against actual FileChangeSupport, history, and disk files.
"""
from pathlib import Path
import os
import re
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parent.parent
SOURCE_ROOT = Path(os.environ.get("CHANGE_CACHE_SOURCE_ROOT", ROOT))
CORE = SOURCE_ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core"
UI = SOURCE_ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui"
base = (ROOT / "tools/verify-file-review.sh").read_text(encoding="utf-8")
stubs = dict(re.findall(r"cat > \"\$STUBS/([^\"]+)\" <<'JAVA'\n(.*?)\nJAVA", base, re.S))
if not stubs:
    raise RuntimeError("File review boundary doubles were not found")

with tempfile.TemporaryDirectory(prefix="codex-change-cache-build-") as directory:
    build = Path(directory)
    sources = []
    for name, text in stubs.items():
        path = build / "stubs" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        sources.append(path)
    sources += [CORE / (name + ".java") for name in (
        "JsonValues", "FileChangeRecord", "TurnFileChanges", "UnifiedDiffApplier",
    )]
    sources += [UI / (name + ".java") for name in (
        "CodexCompareEditorInput", "HistoricalFileReview", "HistoricalReviewStore",
        "HistoricalChangeReference", "TurnReviewComposer", "TurnChangeHistory", "FileChangeSupport",
    )]
    if (UI / "WorkspaceChangeCapture.java").is_file():
        sources.append(UI / "WorkspaceChangeCapture.java")
    scheduler = UI / "SwtUiScheduler.java"
    if scheduler.is_file():
        sources.append(scheduler)
    sources.append(ROOT / "standalone/smoke/ChangeCacheLifetimeTestMain.java")
    classes = build / "classes"
    classes.mkdir()
    subprocess.run([
        "javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
        "-d", str(classes), *map(str, sources),
    ], check=True)
    result = subprocess.run([
        "java", "-cp", str(classes), "jp.updateit.editroom.mcchappy.ui.ChangeCacheLifetimeTestMain", *sys.argv[1:],
    ], check=False)
    raise SystemExit(result.returncode)
