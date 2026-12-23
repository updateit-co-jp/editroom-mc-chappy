#!/usr/bin/env python3
"""Exercise real rename collection/composition with Eclipse test doubles, on any OS."""
from pathlib import Path
import os
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE_ROOT = Path(os.environ.get("RENAME_AUDIT_SOURCE_ROOT", ROOT))
base = (ROOT / "tools/verify-file-review.sh").read_text(encoding="utf-8")
stubs = dict(re.findall(r"cat > \"\$STUBS/([^\"]+)\" <<'JAVA'\n(.*?)\nJAVA", base, re.S))
if not stubs:
    raise RuntimeError("Eclipse file-review test doubles were not found")
core = SOURCE_ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core"
ui = SOURCE_ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui"
with tempfile.TemporaryDirectory(prefix="codex-rename-audit-") as directory:
    build = Path(directory)
    sources = []
    for name, contents in stubs.items():
        path = build / "stubs" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents, encoding="utf-8")
        sources.append(path)
    sources.extend(core / (name + ".java") for name in ("JsonValues", "FileChangeRecord", "TurnFileChanges", "UnifiedDiffApplier"))
    sources.extend(ui / (name + ".java") for name in ("CodexCompareEditorInput", "HistoricalFileReview", "HistoricalReviewStore", "HistoricalChangeReference", "TurnReviewComposer", "TurnChangeHistory", "FileChangeSupport"))
    if (ui / "WorkspaceChangeCapture.java").is_file():
        sources.append(ui / "WorkspaceChangeCapture.java")
    scheduler = ui / "SwtUiScheduler.java"
    if scheduler.is_file():
        sources.append(scheduler)
    sources.append(ROOT / "standalone/smoke/RenameChangeAuditTestMain.java")
    classes = build / "classes"
    result = subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror", "-d", str(classes), *map(str, sources)], check=False)
    if result.returncode:
        raise SystemExit(result.returncode)
    result = subprocess.run(["java", "-cp", str(classes), "jp.updateit.editroom.mcchappy.ui.RenameChangeAuditTestMain"], check=False)
    raise SystemExit(result.returncode)
