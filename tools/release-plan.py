#!/usr/bin/env python3
"""Derive the OSGi qualifier and archive label from a release tag.

EDITROOM release rule (shared with editroom-subclipse):
  development  v1.0.0-dev001 .. v1.0.0-dev999  -> 1.0.0.dev001
  stable       v1.0.0.release                  -> 1.0.0.release

p2 compares qualifiers as strings. The fixed width keeps dev009 < dev010, and
"release" sorts after every "devNNN". An empty qualifier would sort before them.
"""
from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NUMBER = r"(?:0|[1-9][0-9]*)"
TAG = re.compile(rf"v({NUMBER}\.{NUMBER}\.{NUMBER})(?:\.release|-(dev[0-9]{{3}}))")


def product_base() -> str:
    version = ET.parse(ROOT / "pom.xml").getroot().findtext("{*}version", "")
    match = re.fullmatch(rf"({NUMBER}\.{NUMBER}\.{NUMBER})-SNAPSHOT", version)
    if not match:
        raise ValueError(f"invalid product version in pom.xml: {version}")
    return match[1]


def plan(tag: str, base: str) -> dict[str, str]:
    match = TAG.fullmatch(tag)
    if not match or match[2] == "dev000":
        raise ValueError(f"release tag must be vX.Y.Z.release or vX.Y.Z-dev001 through -dev999: {tag}")
    product, label = match[1], match[2]
    if product != base:
        raise ValueError(f"tag {tag} must match the source product version {base}")
    qualifier = label or "release"
    return {
        "prerelease": "true" if label else "false",
        "qualifier": qualifier,
        "release-version": f"{product}-{label}" if label else product,
        "product-version": f"{product}.{qualifier}",
    }


def self_test() -> None:
    assert plan("v1.0.0-dev001", "1.0.0") == {
        "prerelease": "true", "qualifier": "dev001",
        "release-version": "1.0.0-dev001", "product-version": "1.0.0.dev001"}
    assert plan("v1.0.0.release", "1.0.0") == {
        "prerelease": "false", "qualifier": "release",
        "release-version": "1.0.0", "product-version": "1.0.0.release"}
    for tag in ("v1.0.0", "v.1.0.0.release", "v1.0.0.relrease", "v1.0.0.RELEASE", "v1.0.1.release", "main", "1.0.0", "v1.0", "v01.0.0", "v1.0.0-dev", "v1.0.0-dev1", "v1.0.0-dev000",
                "v1.0.0-dev1000", "v1.0.0-DEV001", "v1.0.0-dev001.1", "v1.0.0-release",
                "v1.0.0-RC.1", "v1.0.1-dev001", "v1.0.0-dev001\n"):
        try:
            plan(tag, "1.0.0")
        except ValueError:
            continue
        raise AssertionError(f"invalid release tag accepted: {tag!r}")
    qualifiers = [plan(f"v1.0.0-dev{n:03d}", "1.0.0")["qualifier"] for n in range(1, 1000)]
    qualifiers.append(plan("v1.0.0.release", "1.0.0")["qualifier"])
    assert qualifiers == sorted(set(qualifiers)), "p2 must order dev001..dev999 before the stable build"
    print("RELEASE PLAN TEST PASSED")


if __name__ == "__main__":
    if sys.argv[1:] == ["--test"]:
        self_test()
    elif len(sys.argv) == 2:
        try:
            for key, value in plan(sys.argv[1], product_base()).items():
                print(f"{key}={value}")
        except ValueError as error:
            raise SystemExit(f"RELEASE PLAN FAILED: {error}")
    else:
        raise SystemExit("usage: release-plan.py --test | <tag>")
