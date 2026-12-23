#!/usr/bin/env python3
"""Check that every packaged feature and bundle carries the version planned from the tag."""
from __future__ import annotations

import io
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

from validate_p2_archive import FONT_FEATURE, MAIN_FEATURE, OWN_BUNDLES, built_archive


def artifact_versions(path) -> dict[str, str]:
    versions: dict[str, str] = {}
    with zipfile.ZipFile(path) as archive:
        for entry in archive.namelist():
            match = re.search(r"(?:^|/)(features|plugins)/[^/]+\.jar$", entry)
            if not match:
                continue
            with zipfile.ZipFile(io.BytesIO(archive.read(entry))) as jar:
                if match[1] == "features":
                    root = ET.fromstring(jar.read("feature.xml"))
                    name, version = root.get("id", ""), root.get("version", "")
                else:
                    # Unfold the 72-byte manifest continuation lines first.
                    text = jar.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n", "\n").replace("\n ", "")
                    headers = dict(line.split(": ", 1) for line in text.splitlines() if ": " in line)
                    name = headers["Bundle-SymbolicName"].split(";")[0].strip()
                    version = headers["Bundle-Version"].strip()
            if name in versions:
                raise AssertionError(f"{path.name} contains {name} more than once")
            versions[name] = version
    return versions


def main() -> int:
    if len(sys.argv) != 3:
        raise SystemExit("usage: verify-release-version.py <release-version> <product-version>")
    release_version, product_version = sys.argv[1:]
    expected = {name: product_version for name in (*OWN_BUNDLES, MAIN_FEATURE, FONT_FEATURE)}
    for kind in ("update-site", "dropins", "zero-network-installer"):
        path = built_archive(kind)
        if path.name != f"editroom-mc-chappy-{kind}-{release_version}.zip":
            raise AssertionError(f"archive name does not match release {release_version}: {path.name}")
        actual = artifact_versions(path)
        if actual != expected:
            raise AssertionError(f"{path.name} versions differ from {product_version}: {actual}")
        print(f"{path.name}: all artifacts are {product_version}")
    print("RELEASE VERSION VALIDATION PASSED")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (AssertionError, KeyError, ET.ParseError, zipfile.BadZipFile) as error:
        print(f"RELEASE VERSION VALIDATION FAILED: {error}", file=sys.stderr)
        raise SystemExit(1)
