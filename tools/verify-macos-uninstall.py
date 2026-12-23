#!/usr/bin/env python3
"""Check macOS target resolution without running a real removal or sudo."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "installer/uninstall-macos.command"


def main():
    with tempfile.TemporaryDirectory() as tmp:
        base = Path(tmp).resolve()
        app = base / "Example IDE.app"
        eclipse = app / "Contents/Eclipse"
        launcher = app / "Contents/MacOS/eclipse"
        launcher.parent.mkdir(parents=True)
        (eclipse / "plugins").mkdir(parents=True)
        marker = base / "removal"
        for name, script in (("rm", 'printf "%s\\n" "$@" > "$MARKER"'), ("sudo", "exit 99")):
            command = base / name
            command.write_text("#!/bin/sh\n" + script + "\n")
            command.chmod(0o755)

        def check(target, valid):
            marker.unlink(missing_ok=True)
            env = dict(os.environ, PATH=str(base) + os.pathsep + os.environ["PATH"], MARKER=str(marker))
            result = subprocess.run(["sh", str(SCRIPT), str(target)], env=env,
                                    capture_output=True, text=True)
            if valid:
                assert result.returncode == 0, result.stderr
                assert marker.read_text().splitlines() == ["-rf", str(eclipse / "dropins/mc-chappy")]
            else:
                assert result.returncode != 0 and not marker.exists(), target

        check(launcher, False)
        launcher.mkdir()
        check(launcher, False)
        launcher.rmdir()
        launcher.touch()
        for target in (launcher, app, str(app) + "/", eclipse):
            check(target, True)
        check(base / "Other.app", False)
        print("macOS uninstall target checks passed")


if __name__ == "__main__":
    main()
