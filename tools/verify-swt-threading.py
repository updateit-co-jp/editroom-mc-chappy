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



def without_calls(text: str, opening: str) -> str:
    """Blank out opening(...) calls, keeping line numbers. Good enough for this file's style."""
    result = text
    for match in re.finditer(opening, text):
        depth, index = 1, match.end()
        while depth:
            # Skip string literals so that a parenthesis in a message does not count.
            literal = re.compile(r'"(?:\\.|[^"\\])*"').match(text, index)
            if literal:
                index = literal.end()
                continue
            depth += {"(": 1, ")": -1}.get(text[index], 0)
            index += 1
        body = re.sub(r"[^\n]", " ", text[match.start():index])
        result = result[:match.start()] + body + result[index:]
    return result


# App Server and local events arrive on worker threads. These are only recorded in the run
# journal, so onNotification sees them solely while the UI thread replays that journal.
JOURNAL_ONLY = {"item/localSteer", "item/localUserInput", "item/localSteerRejected",
                "item/localSettingsUpdate", "item/localSettingsRejected"}
view = UI_SRC / "CodexView.java"
view_source = view.read_text(encoding="utf-8")
start = view_source.index("    public void onNotification(String method, Map<String, Object> params) {")
end = view_source.index("\n    }\n", start)
handler = without_calls(view_source[start:end], r"\b(?:ui|uiForRun|uiTimer|scheduler\.async)\(")
cases = list(re.finditer(r"^        case (.*?) ->", handler, re.MULTILINE | re.DOTALL))
if not cases:
    violations.append("CodexView.onNotification: no event cases found; update this audit")
for number, case in enumerate(cases):
    if set(re.findall(r'"([^"]+)"', case.group(1))) <= JOURNAL_ONLY:
        continue
    limit = cases[number + 1].start() if number + 1 < len(cases) else len(handler)
    for match in re.finditer(r"\bchatRenderer\.|\bflushPending\w+Now\(", handler[case.end():limit]):
        line = view_source.count("\n", 0, start + case.end() + match.start()) + 1
        violations.append(f"{view.relative_to(ROOT)}:{line}: {case.group(1).strip()} paints outside ui(...)")
for path in sorted(UI_SRC.glob("*.java")):
    for name in re.findall(r'publishLocalEvent\([^;]*?"(item/local\w+)"', path.read_text(encoding="utf-8")):
        if name in JOURNAL_ONLY:
            violations.append(f"{path.relative_to(ROOT)}: {name} is published live; wrap its View case in ui(...)")

if violations:
    print("SWT THREADING SOURCE AUDIT FAILED")
    print("\n".join(violations))
    raise SystemExit(1)

print("SWT THREADING SOURCE AUDIT PASSED")
