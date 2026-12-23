#!/usr/bin/env python3
from __future__ import annotations

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
UI_SRC = ROOT / "plugins" / "jp.updateit.editroom.mcchappy.ui" / "src" / "jp" / "updateit" / "editroom" / "mcchappy" / "ui"

violations: list[str] = []
for path in sorted(UI_SRC.glob("*.java")):
    text = path.read_text(encoding="utf-8")
    relative = path.relative_to(ROOT)
    if path.name != "SwtUiScheduler.java":
        for pattern, message in (
            (r"\.timerExec\s*\(", "direct timerExec is forbidden; use SwtUiScheduler"),
            (r"\.asyncExec\s*\(", "direct asyncExec is forbidden; use SwtUiScheduler"),
        ):
            for match in re.finditer(pattern, text):
                line = text.count("\n", 0, match.start()) + 1
                violations.append(f"{relative}:{line}: {message}")
    for pattern, message in (
        (r"Display\.getDefault\s*\(", "Display.getDefault is forbidden in UI callback paths"),
        (r"getControl\s*\(\)\.getDisplay\s*\(\)\.asyncExec", "Widget-derived Display access from async callbacks is forbidden"),
        (r"transcript\.getDisplay\s*\(\)\.timerExec", "transcript timer registration bypasses SwtUiScheduler"),
    ):
        for match in re.finditer(pattern, text):
            line = text.count("\n", 0, match.start()) + 1
            violations.append(f"{relative}:{line}: {message}")

if violations:
    print("SWT THREADING SOURCE AUDIT FAILED")
    print("\n".join(violations))
    raise SystemExit(1)

print("SWT THREADING SOURCE AUDIT PASSED")
