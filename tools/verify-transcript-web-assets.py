#!/usr/bin/env python3
"""Optional local smoke: JDK 21 + Firefox ESR. This does not test SWT integration."""
import base64
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / "plugins/jp.updateit.editroom.mcchappy.ui"
SRC = UI / "src/jp/updateit/editroom/mcchappy/ui"
SMOKE = ROOT / "standalone/smoke"
CORE_SRC = ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src"


def csp_hash(js):
    digest = hashlib.sha256(js.encode("utf-8")).digest()
    return "'sha256-" + base64.b64encode(digest).decode("ascii") + "'"


def run(directory):
    stubs = directory / "stubs"
    for name, content in json.loads((ROOT / "standalone/renderer-stubs.json").read_text(encoding="utf-8")).items():
        stub = stubs / name
        stub.parent.mkdir(parents=True, exist_ok=True)
        stub.write_text(content, encoding="utf-8")
    # Resolve further dependencies on demand; Eclipse stubs take precedence.
    sources = os.pathsep.join(map(str, [stubs, CORE_SRC, UI / "src"]))
    subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-implicit:class",
                    "-sourcepath", sources, "-d", directory,
                    SRC / "ConversationMarkdown.java", SRC / "TranscriptWebProjection.java",
                    SMOKE / "TranscriptWebProjectionTestMain.java"], check=True)
    shell = directory / "shell.html"
    subprocess.run(["java", "-cp", os.pathsep.join(map(str, [directory, UI])),
                    "jp.updateit.editroom.mcchappy.ui.TranscriptWebProjectionTestMain", shell], check=True)

    # Keep the exact production script, style and their hashes. Grant only
    # these two additional fixture scripts permission in the test document.
    before = "const events=[];window.codexTranscriptEvent=v=>events.push(JSON.parse(v));"
    after = "\n".join((SMOKE / name).read_text(encoding="utf-8")
                      for name in ("TranscriptWebViewTest.js", "TranscriptActivityCollapseTest.js"))
    page = shell.read_text(encoding="utf-8")
    page = page.replace("script-src ", f"script-src {csp_hash(before)} {csp_hash(after)} ", 1)
    page = page.replace("<script>", f"<script>{before}</script>\n<script>", 1)
    page = page.replace("</body>", f"<script>{after}</script></body>", 1)
    fixture = directory / "fixture.html"
    fixture.write_bytes(page.encode("utf-8"))
    for contrast in (False, True):
        for size in ("440,750", "260,240"):
            check_browser(directory, fixture, contrast, size)


def check_browser(directory, fixture, contrast, size):
    profile = directory / (("contrast-" if contrast else "profile-") + size)
    profile.mkdir()
    settings = 'user_pref("browser.dom.window.dump.enabled", true);\n'
    if contrast:
        settings += 'user_pref("browser.display.document_color_use", 2);\n'
    (profile / "user.js").write_text(settings, encoding="utf-8")
    result = subprocess.run(["firefox", "--headless", "--no-remote", "--offline", "--profile", profile,
                             "--window-size", size, "--screenshot", directory / "probe.png",
                             fixture.as_uri()], check=True, timeout=45, capture_output=True,
                            encoding="utf-8", errors="replace")
    collapse = [line for line in result.stdout.splitlines() if line.startswith("TRANSCRIPT COLLAPSE FIXTURE")]
    if collapse != ["TRANSCRIPT COLLAPSE FIXTURE PASS"]:
        raise SystemExit(collapse or "Firefox did not report the activity collapse result")
    messages = [line for line in result.stdout.splitlines() if line.startswith("TRANSCRIPT FIXTURE")]
    if messages != ["TRANSCRIPT FIXTURE PASS " + ("forced" if contrast else "normal")]:
        raise SystemExit(messages or "Firefox did not report the fixture result")
    print(messages[0], size)


if __name__ == "__main__":
    (ROOT / "tmp").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=ROOT / "tmp") as tmp:
        run(Path(tmp))
