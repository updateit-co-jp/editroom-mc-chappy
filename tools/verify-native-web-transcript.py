#!/usr/bin/env python3
"""Exercise the packaged transcript with real Eclipse/SWT, without the CLI.

Supply an unpacked, unmodified Linux x86_64 Eclipse Platform 4.36 and a
display (e.g. xvfb-run). All writes go to a temporary copy and workspace.
"""
from __future__ import annotations

import argparse
import io
import os
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

from validate_p2_archive import FONT_BUNDLE, ROOT, built_archive, validate

ID = "jp.updateit.editroom.mcchappy.webchecks"
HOST = "jp.updateit.editroom.mcchappy.ui"
JAVA_PACKAGE = "jp.updateit.editroom.mcchappy.ui"
CLASS = "NativeWebTranscriptAcceptance"


def install(runtime: Path, source: Path, temp: Path, omit_font: bool = False) -> None:
    info = runtime / "configuration/org.eclipse.equinox.simpleconfigurator/bundles.info"
    config = info.read_text(encoding="utf-8")
    with zipfile.ZipFile(source) as archive:
        for name in archive.namelist():
            if not name.startswith("plugins/") or not name.endswith(".jar"):
                continue
            data = archive.read(name)
            with zipfile.ZipFile(io.BytesIO(data)) as bundle:
                manifest = bundle.read("META-INF/MANIFEST.MF").replace(b"\r\n ", b"").decode()
            fields = dict(s.split(": ", 1) for s in manifest.splitlines() if ": " in s)
            symbolic = fields["Bundle-SymbolicName"].split(";")[0]
            if omit_font and symbolic == FONT_BUNDLE:
                continue
            if symbolic + "," in config:
                raise ValueError(f"Use a clean Eclipse Platform without {symbolic}")
            target = runtime / "plugins" / Path(name).name
            target.write_bytes(data)
            config += f"{symbolic},{fields['Bundle-Version']},plugins/{target.name},4,false\n"

    classes = temp / "classes"
    classes.mkdir()
    subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8",
                    "-sourcepath", str(ROOT / "standalone/native"),
                    "-cp", str(runtime / "plugins/*"), "-d", str(classes),
                    str(ROOT / f"standalone/native/{CLASS}.java"),
                    str(ROOT / "standalone/native/NativePagedFileLinkAcceptance.java")], check=True, timeout=60)
    fragment = runtime / f"plugins/{ID}_1.0.0.jar"
    with zipfile.ZipFile(fragment, "w", zipfile.ZIP_DEFLATED) as bundle:
        bundle.writestr("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nBundle-ManifestVersion: 2\n"
                        f"Bundle-SymbolicName: {ID};singleton:=true\nBundle-Version: 1.0.0\n"
                        f"Fragment-Host: {HOST}\nRequire-Bundle: org.eclipse.equinox.app\n"
                        "Bundle-RequiredExecutionEnvironment: JavaSE-21\n\n")
        bundle.writestr("fragment.xml",
                        '<fragment><extension point="org.eclipse.core.runtime.applications" id="webAcceptance">'
                        f'<application thread="main"><run class="{JAVA_PACKAGE}.{CLASS}"/></application>'
                        '</extension></fragment>')
        for path in classes.rglob("*.class"):
            bundle.write(path, path.relative_to(classes).as_posix())
    config += f"{ID},1.0.0,plugins/{fragment.name},4,false\n"
    info.write_text(config, encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--eclipse", type=Path, required=True)
    parser.add_argument("--p2", type=Path, help="default: the update-site ZIP in dist/")
    parser.add_argument("--expect", choices=("web", "fallback"), required=True,
                        help="Require WebKit or explicitly exercise a machine without it.")
    parser.add_argument("--omit-font", action="store_true", help="Verify WebView without the optional font installed.")
    parser.add_argument("--history-opens", type=int, default=0, metavar="N",
                        help="Only open and close the history dialog N times (GTK crash check).")
    args = parser.parse_args()
    args.p2 = args.p2 or built_archive("update-site")
    if args.omit_font and args.expect != "web":
        parser.error("--omit-font needs --expect web")
    if not os.environ.get("DISPLAY"):
        parser.error("An X display is required.")
    validate(args.p2)
    if args.history_opens > 0:
        verify(args.eclipse, args.p2, args.expect, False, args.history_opens)
        return
    font_variants = (True,) if args.omit_font else ((False, True) if args.expect == "web" else (False,))
    for omit_font in font_variants:
        verify(args.eclipse, args.p2, args.expect, omit_font)


def verify(eclipse: Path, p2: Path, expect: str, omit_font: bool, history_opens: int = 0) -> None:
    with tempfile.TemporaryDirectory(prefix="codex-web-transcript-") as directory:
        temp = Path(directory).resolve()
        runtime = temp / "eclipse"
        shutil.copytree(eclipse, runtime)
        install(runtime, p2, temp, omit_font=omit_font)
        launcher = next((runtime / "plugins").glob("org.eclipse.equinox.launcher_*.jar"))
        command = ["java", "-Xmx768m", "-Duser.home=" + str(temp),
                   "-Djava.io.tmpdir=" + str(temp), "-Dcodex.web.expect=" + expect,
                   "-Dcodex.web.omitFont=" + str(omit_font).lower(),
                   f"-Dcodex.web.historyOpens={history_opens}",
                   "-jar", str(launcher), "-install", str(runtime),
                   "-configuration", str(runtime / "configuration"), "-data", str(temp / "workspace"),
                   "-application", HOST + ".webAcceptance", "-nosplash", "-consoleLog", "-clean"]
        result = subprocess.run(command, cwd=temp, env={**os.environ, "HOME": str(temp),
                                "GDK_BACKEND": "x11"}, text=True, errors="replace",
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=90 + history_opens)
        print(result.stdout)
        result.check_returncode()
        if "PASS native transcript: " + expect not in result.stdout:
            raise SystemExit("The native application did not report the expected renderer.")


if __name__ == "__main__":
    main()
