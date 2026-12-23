"""Check EDITROOM package policy against synthetic source trees."""
from pathlib import Path
import runpy
from tempfile import TemporaryDirectory
import unittest

VERIFY = runpy.run_path(str(Path(__file__).with_name("verify-build-layout.py")))["verify_java_namespace"]
PACKAGE = "jp.updateit.editroom.mcchappy.core"
SIGNATURE = "plugins/core/src/jp/updateit/editroom/mcchappy/core/Example.java"


class NamespaceTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source(SIGNATURE, f"package {PACKAGE};\nclass Example {{}}\n")

    def source(self, path, text):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")

    def test_package_path_matches_and_standalone_can_be_flat(self):
        self.source("standalone/Fixture.java.in", f"package {PACKAGE};\n")
        self.source("standalone/UnnamedFixture.java", "class UnnamedFixture {}\n")
        VERIFY(self.root)

    def test_ignore_pseudo_declarations_in_comments(self):
        self.source(SIGNATURE, f"/* sample\npackage old.example;\n*/\npackage {PACKAGE};\n")
        VERIFY(self.root)
        self.source(SIGNATURE, f"/*\npackage {PACKAGE};\n*/\npackage old.example;\n")
        with self.assertRaisesRegex(AssertionError, "Example.java"):
            VERIFY(self.root)

    def test_reject_wrong_project_namespace(self):
        self.source("standalone/Fixture.java.in", "package jp.updateit.editroom.other;\n")
        with self.assertRaisesRegex(AssertionError, "Fixture.java.in"):
            VERIFY(self.root)

    def test_reject_editroom_package_in_wrong_directory(self):
        self.source("plugins/core/src/wrong/Example.java", f"package {PACKAGE};\n")
        with self.assertRaisesRegex(AssertionError, "wrong/Example.java"):
            VERIFY(self.root)


if __name__ == "__main__":
    unittest.main()
