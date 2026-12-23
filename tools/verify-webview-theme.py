#!/usr/bin/env python3
"""Check WebView colour contrast for both Codex palettes.

Reads the palette from CodexPalette.java and the fixed colours from
transcript.css so a colour change that makes text unreadable fails the build.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
UI = ROOT / "plugins/jp.updateit.editroom.mcchappy.ui"
FIELDS = ["window", "surface", "input", "prompt", "promptOutline", "transcript", "fg", "muted", "border",
          "selection", "user", "plan", "aux", "codeBg", "codeFg", "assistantHead", "userHead", "planHead",
          "auxHead"]


def lin(c):
    c /= 255
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def lum(rgb):
    return 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2])


def ratio(a, b):
    hi, lo = max(lum(a), lum(b)), min(lum(a), lum(b))
    return (hi + 0.05) / (lo + 0.05)


def over(alpha, base, grey=128):
    return tuple(round(grey * alpha + c * (1 - alpha)) for c in base)


def hex_rgb(value):
    return tuple(int(value[i:i + 2], 16) for i in (1, 3, 5))


def palettes():
    source = (UI / "src/jp/updateit/editroom/mcchappy/ui/CodexPalette.java").read_text(encoding="utf-8")
    result = {}
    for name in ("darkPalette", "lightPalette"):
        # Split on the method definition: the first "darkPalette()" in the file is a call site.
        definition = f"private static CodexPalette {name}()"
        if source.count(definition) != 1:
            sys.exit(f"CodexPalette.java: cannot find {definition}")
        body = source.split(definition, 1)[1].split("return new CodexPalette(", 1)[1].split(");", 1)[0]
        colors = [tuple(map(int, m)) for m in re.findall(r"rgb\((\d+),\s*(\d+),\s*(\d+)\)", body)]
        if len(colors) != len(FIELDS):
            sys.exit(f"{name}: expected {len(FIELDS)} colours, found {len(colors)}")
        result[name] = dict(zip(FIELDS, colors))
    return result


css = (UI / "webview/transcript.css").read_text(encoding="utf-8")
failures = []


def check(label, fg, bg, minimum):
    value = ratio(fg, bg)
    if value < minimum:
        failures.append(f"{label}: {value:.2f} < {minimum}")


def css_color(pattern):
    match = re.search(pattern, css)
    if not match:
        sys.exit(f"transcript.css: missing {pattern}")
    return hex_rgb(match.group(1))


syntax = {
    "keyword": css_color(r"pre \.keyword \{ color: (#[0-9a-fA-F]{6})"),
    "literal": css_color(r"pre \.literal \{ color: (#[0-9a-fA-F]{6})"),
    "comment": css_color(r"pre \.comment \{ color: (#[0-9a-fA-F]{6})"),
    "link": css_color(r"--code-link: (#[0-9a-fA-F]{6})"),
}
overlays = {name: float(re.search(rf"--{name}: rgba\(128, 128, 128, ([\d.]+)\)", css).group(1))
            for name in ("hover", "inline", "stripe", "stripe-head")}

checked = palettes()
if set(checked) != {"darkPalette", "lightPalette"} or checked["darkPalette"] == checked["lightPalette"]:
    sys.exit("expected two distinct palettes")
if not (checked["darkPalette"]["codeBg"] != checked["lightPalette"]["codeBg"]
        and lum(checked["darkPalette"]["transcript"]) < 0.5 < lum(checked["lightPalette"]["transcript"])):
    sys.exit("palette extraction did not yield one dark and one light palette")

for name, p in checked.items():
    for token, color in syntax.items():
        check(f"{name} code {token}", color, p["codeBg"], 4.5)
    check(f"{name} code text", p["codeFg"], p["codeBg"], 7)
    check(f"{name} muted on transcript", p["muted"], p["transcript"], 4.5)
    check(f"{name} assistant header", p["assistantHead"], p["transcript"], 4.5)
    check(f"{name} user header", p["userHead"], p["user"], 4.5)
    check(f"{name} plan header", p["planHead"], p["plan"], 4.5)
    check(f"{name} aux header", p["auxHead"], p["aux"], 4.5)
    check(f"{name} selection text", p["fg"], p["selection"], 4.5)
    # Every surface an article can sit on, then every overlay that can be stacked
    # on it: table header (stripe-head), striped row, inline code, hover. A table
    # inside a plan, inline code inside a table header, etc. all appear in real output.
    for surface in ("transcript", "user", "plan", "aux"):
        base = p[surface]
        check(f"{name} text on {surface}", p["fg"], base, 7)
        check(f"{name} link on {surface}", p["assistantHead"], base, 4.5)
        # Overlays that can really stack: a table header/row on any surface, prose
        # inline code on any surface. Table inline code is outlined, never filled,
        # and links have no hover fill (only buttons do, so hover only gets text).
        stacks = {"": [], "stripe-head": ["stripe-head"], "stripe": ["stripe"], "inline": ["inline"]}
        for label, layers in stacks.items():
            color = base
            for layer in layers:
                color = over(overlays[layer], color)
            where = f"{surface}+{label}" if label else surface
            check(f"{name} text on {where}", p["fg"], color, 4.5)
            check(f"{name} link on {where}", p["assistantHead"], color, 4.5)
        for layers in (["hover"], ["stripe-head", "hover"], ["stripe", "hover"], ["inline", "hover"]):
            color = base
            for layer in layers:
                color = over(overlays[layer], color)
            check(f"{name} text on {surface}+{'+'.join(layers)}", p["fg"], color, 4.5)

if re.search(r"var\(--code\)", css):
    failures.append("transcript.css must not use the retired --code variable")
if failures:
    print("\n".join(failures))
    sys.exit(1)
print("WebView theme contrast OK")
