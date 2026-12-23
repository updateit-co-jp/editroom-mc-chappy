#!/usr/bin/env python3
"""Exercise the actual native launchers in a disposable Eclipse-shaped installation."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

INSTALLER = Path(__file__).resolve().parents[1] / "installer"
PRODUCT = "jp.updateit.editroom.mcchappy."
BUNDLES = ("core", "ui", "fonts", "svn.cli", "tools.eclipse")
FEATURES = ("feature", "fonts.feature")
NOTICES = ("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md", "THIRD_PARTY_NOTICES_ja.md", "LICENSES/Apache-2.0.txt")


def files(root):
    return {p.relative_to(root).as_posix(): p.read_bytes() for p in root.rglob("*") if p.is_file()}


class OfflineUpdate(unittest.TestCase):
    def exercise(self, family):
        with tempfile.TemporaryDirectory(prefix="mc-offline-") as t:
            top = Path(t)
            pkg = top / "Package with spaces"
            shutil.copytree(INSTALLER, pkg)
            root = top / "My IDE.app" / "Contents" / "Eclipse"
            (root / "plugins").mkdir(parents=True)
            dest = root / "dropins" / "mc-chappy"
            foreign = root / "dropins" / "other"
            foreign.mkdir(parents=True)
            (foreign / "sentinel").write_bytes(b"other")
            workspace = top / "not-an-install-target"
            workspace.write_bytes(b"project source")
            payload = pkg / "payload/mc-chappy"
            hashes = pkg / "checksums"
            entries = [f"eclipse/{category}/{PRODUCT}{name}_1.0.0.release.jar"
                       for category, names in (("plugins", BUNDLES), ("features", FEATURES)) for name in names]
            for rel in [*entries, *NOTICES]:
                src, chk = payload/rel, hashes/(rel+".sha256")
                data = ("package fixture: "+rel).encode()
                src.parent.mkdir(parents=True, exist_ok=True)
                chk.parent.mkdir(parents=True, exist_ok=True)
                src.write_bytes(data)
                chk.write_text(hashlib.sha256(data).hexdigest()+"\n")
            if family == "windows":
                shell = shutil.which("pwsh") or shutil.which("powershell")
                if not shell:
                    self.skipTest("PowerShell is not installed")
                cmd = [shell, "-NoProfile", "-NonInteractive", "-File", str(pkg / "install-windows.ps1"), "-EclipsePath", str(root)]
            else:
                entry = "install-linux.sh" if family == "linux" else "install-macos.command"
                target = root if family == "linux" else root.parent.parent
                cmd = ["sh", str(pkg / entry), str(target)]
            def attempt(success, wrapper=None):
                env = os.environ.copy()
                if wrapper is not None:
                    env["PATH"] = str(wrapper) + os.pathsep + env["PATH"]
                p = subprocess.run(cmd, capture_output=True, text=True, env=env, timeout=30)
                self.assertEqual(p.returncode == 0, success, p.stdout+p.stderr)
                self.assertEqual("Installed to " in p.stdout, success, p.stdout+p.stderr)
                self.assertEqual(files(foreign), {"sentinel":b"other"})
                self.assertEqual(workspace.read_bytes(), b"project source")
                self.assertFalse((root/".mc-chappy-install").exists())
            ui = payload/next(rel for rel in entries if ".ui_" in rel)
            original = ui.read_bytes()
            ui.unlink()
            attempt(False)
            self.assertFalse(dest.exists())
            ui.write_bytes(original)
            attempt(True)
            self.assertEqual(files(dest), files(payload))
            # Use a distinguishable old installation to detect loss or partial replacement.
            (dest/"old-version.marker").write_bytes(b"keep until successful install")
            old = files(dest)
            for variant in ("missing JAR", "changed bytes", "missing checksum", "missing notice", "duplicate version"):
                with self.subTest(family=family, variant=variant):
                    chk = hashes/(ui.relative_to(payload).as_posix()+".sha256")
                    notice = payload/"NOTICE"
                    b = chk.read_bytes()
                    nb = notice.read_bytes()
                    extra = ui.with_name(ui.name.replace("1.0.0.release", "1.0.0.dev001"))
                    if variant=="missing JAR": ui.unlink()
                    if variant=="changed bytes": ui.write_bytes(b"broken")
                    if variant=="missing checksum": chk.unlink()
                    if variant=="missing notice": notice.unlink()
                    if variant=="duplicate version": extra.write_bytes(b"another version")
                    attempt(False)
                    self.assertEqual(files(dest),old)
                    ui.write_bytes(original); chk.write_bytes(b); notice.write_bytes(nb)
                    extra.unlink(missing_ok=True)
            if family != "windows":
                for executable, condition, argument in [("cp", "*.ui_*.jar", "$1"), ("mv", "*/.mc-chappy-install/new", "$1")]:
                    with self.subTest(family=family,failure=executable):
                        wrappers=top/("wrap-"+executable); wrappers.mkdir()
                        shim=wrappers/executable
                        real=shutil.which(executable)
                        shim.write_text(f'#!/bin/sh\ncase "{argument}" in {condition}) exit 9;; esac\nexec "{real}" "$@"\n')
                        shim.chmod(0o755)
                        attempt(False,wrappers)
                        self.assertEqual(files(dest),old)
                # The remaining backup must not be deleted if rollback itself fails.
                wrappers = top / "wrap-rollback"
                wrappers.mkdir()
                shim = wrappers / "mv"
                shim.write_text('#!/bin/sh\ncase "$1" in */.mc-chappy-install/new|*/.mc-chappy-install/previous) exit 9;; esac\n'
                                + f'exec "{shutil.which("mv")}" "$@"\n')
                shim.chmod(0o755)
                failed = subprocess.run(cmd, env=dict(os.environ, PATH=str(wrappers) + os.pathsep + os.environ["PATH"]),
                                        capture_output=True, text=True, timeout=30)
                pending = root / ".mc-chappy-install"
                self.assertNotEqual(0, failed.returncode)
                self.assertNotIn("Installed to ", failed.stdout)
                self.assertIn(str(pending / "previous"), failed.stderr)
                self.assertFalse(dest.exists())
                self.assertEqual(files(pending / "previous"), old)
                self.assertEqual(files(foreign), {"sentinel": b"other"})
                (pending / "previous").rename(dest)
                shutil.rmtree(pending)
            lock = root/".mc-chappy-install"
            lock.mkdir()
            (lock/"sentinel").write_bytes(b"another installer")
            busy = subprocess.run(cmd,capture_output=True,timeout=30)
            self.assertNotEqual(0,busy.returncode)
            self.assertEqual((lock/"sentinel").read_bytes(),b"another installer")
            self.assertEqual(files(dest),old)
            shutil.rmtree(lock)
            attempt(True)
            self.assertEqual(files(dest),files(payload))

    @unittest.skipIf(os.name=="nt", "native POSIX launcher")
    def test_linux(self): self.exercise("linux")
    @unittest.skipIf(os.name=="nt", "native POSIX launcher")
    def test_macos_bundle_layout(self): self.exercise("macos")
    def test_windows(self): self.exercise("windows")


if __name__ == "__main__":
    unittest.main()
