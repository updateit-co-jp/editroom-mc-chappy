#!/usr/bin/env python3
"""Offline fixtures: no GitHub calls and no real releases or assets."""
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("draft", ROOT / "tools/create-release-draft.py")
draft = importlib.util.module_from_spec(spec)
spec.loader.exec_module(draft)


class GuardTest(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.dist = Path(t.name)
        self.tag = "v1.0.0.release"
        self.version = "1.0.0"
        self.notes = self.dist / "notes"
        self.notes.write_text("release notes")
        for role in ("update-site", "dropins", "zero-network-installer"):
            for end in (".zip", ".zip.sha256"):
                (self.dist / ("editroom-mc-chappy-" + role + "-1.0.0" + end)).write_text("fixture")
        self.calls = []

    def attempt(self, pages, prerelease=False):
        def run(argv, **kwargs):
            self.calls.append(argv)
            if argv[1] == "api":
                return subprocess.CompletedProcess(argv, 0, stdout=json.dumps(pages))
            return subprocess.CompletedProcess(argv, 0)
        draft.create("example/project", self.tag, self.version, prerelease, self.notes, self.dist, run)

    def test_new_is_draft_only(self):
        self.attempt([[]])
        self.assertEqual(self.calls[0][2:4], ["--paginate", "--slurp"])
        self.assertEqual(self.calls[1][1:4], ["release", "create", self.tag])
        self.assertIn("--draft", self.calls[1])
        self.assertIn("--verify-tag", self.calls[1])
        self.assertNotIn("--prerelease", self.calls[1])
        self.assertEqual(sum(v.endswith((".zip", ".sha256")) for v in self.calls[1]), 6)

    def test_development_keeps_full_archive_label(self):
        self.version = "1.0.0-dev008"
        self.tag = "v" + self.version
        for path in self.dist.glob("*.zip*"):
            path.rename(path.with_name(path.name.replace("1.0.0", self.version)))
        self.attempt([[]], True)
        self.assertIn("--prerelease", self.calls[1])

    def test_existing_never_mutated_including_rerun(self):
        for is_draft in [False, True]:
            pages = [[{"tag_name": "v0.9"}], [{"tag_name": self.tag, "draft": is_draft,
                      "body": "hand reviewed", "assets": [{"digest": "fixture"}]}]]
            before = json.dumps(pages)
            self.calls.clear()
            with self.assertRaisesRegex(ValueError, "nothing was changed"):
                self.attempt(pages)
            self.assertEqual([cmd[1] for cmd in self.calls], ["api"])
            self.assertEqual(before, json.dumps(pages))

    def test_bad_listing_or_missing_file_cannot_create(self):
        with self.assertRaises(ValueError):
            self.attempt({})
        self.assertEqual(len(self.calls), 1)
        self.notes.unlink()
        with self.assertRaises(ValueError):
            self.attempt([[]])
        self.assertEqual(len(self.calls), 1)

    def test_queued_same_tag_rerun_only_reads(self):
        workflow = (ROOT / ".github/workflows/release_build.yml").read_text()
        release_job = workflow.split("  draft-release:", 1)[1]
        self.assertIn("group: release-draft-${{ github.ref }}", release_job)
        self.assertIn("cancel-in-progress: false", release_job)
        self.attempt([[]])
        with self.assertRaises(ValueError):
            self.attempt([[{"tag_name": self.tag, "draft": True}]])
        self.assertEqual([cmd[1] for cmd in self.calls], ["api", "release", "api"])


if __name__ == "__main__":
    unittest.main()
