#!/usr/bin/env python3
"""Create a new GitHub draft. Never edit, publish, or upload to an existing release."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys


def create(repo, tag, release_version, prerelease, notes, dist, run=subprocess.run):
    roles = ("update-site", "dropins", "zero-network-installer")
    assets = []
    for role in roles:
        name = f"editroom-mc-chappy-{role}-{release_version}.zip"
        assets.extend([dist / name, dist / (name + ".sha256")])
    for path in [notes, *assets]:
        if not path.is_file() or not path.stat().st_size:
            raise ValueError(f"missing or empty release file: {path}")

    # A draft is not reliably found by GET /releases/tags/{tag}. List every page
    # with the job's contents:write token, including drafts. Fail closed on any error.
    pages = json.loads(run(["gh", "api", "--paginate", "--slurp",
                            f"repos/{repo}/releases?per_page=100"],
                           check=True, stdout=subprocess.PIPE, text=True).stdout)
    if not isinstance(pages, list) or not pages or not all(isinstance(p, list) for p in pages):
        raise ValueError("unexpected release listing; refusing to create a draft")
    for page in pages:
        for release in page:
            if release["tag_name"] == tag:
                raise ValueError(f"{tag} already has a release or draft; nothing was changed")
    # 'release create' allocates a NEW release ID. No release edit / upload
    # --clobber call, including when creation or upload fails. Human review
    # is required for any partial draft left by GitHub.
    cmd = ["gh", "release", "create", tag, "--repo", repo, "--verify-tag", "--draft",
           "--title", tag, "--notes-file", str(notes)]
    if prerelease:
        cmd.append("--prerelease")
    run([*cmd, *map(str, assets)], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--release-version", required=True, help="Archive/notes version from release-plan.py")
    parser.add_argument("--prerelease", choices=("true", "false"), required=True)
    a = parser.parse_args()
    try:
        if not os.environ.get("GH_TOKEN"):
            raise ValueError("a contents:write job token is required to include drafts")
        create(os.environ["GITHUB_REPOSITORY"], a.tag, a.release_version, a.prerelease == "true",
               Path(f"release-notes/RELEASE_NOTES_{a.release_version}.md"), Path("dist"))
    except (OSError, KeyError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(f"Draft creation stopped: {error}")
