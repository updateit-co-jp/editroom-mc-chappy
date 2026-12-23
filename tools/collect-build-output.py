#!/usr/bin/env python3
from __future__ import annotations

import hashlib
import sys
from pathlib import Path

from validate_p2_archive import built_archive, validate, validate_dropins, validate_zero_network_installer

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
REPOSITORY = DIST / "repository"


def checksum(path: Path) -> None:
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    path.with_suffix(path.suffix + ".sha256").write_text(
        f"{digest}  {path.name}\n", encoding="ascii"
    )


def main() -> int:
    if not REPOSITORY.is_dir():
        raise SystemExit(f"p2 repository not found: {REPOSITORY}")
    # Maven's verify phase has already recreated dist/ with the three archives
    # and dist/repository. Keep them: unlike Tycho's raw output they carry the legal notices.
    p2 = built_archive("update-site")
    dropins = built_archive("dropins")
    zero_network = built_archive("zero-network-installer")

    validate(p2)
    validate_dropins(dropins)
    validate_zero_network_installer(zero_network)
    checksum(p2)
    checksum(dropins)
    checksum(zero_network)

    print("BUILD OUTPUT COLLECTED")
    print(f"- p2 directory: {REPOSITORY}")
    print(f"- thin p2 ZIP:  {p2}")
    print(f"- dropins ZIP:  {dropins}")
    print(f"- zero-network: {zero_network}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (AssertionError, OSError) as error:
        print(f"BUILD OUTPUT COLLECTION FAILED: {error}", file=sys.stderr)
        raise SystemExit(1)
