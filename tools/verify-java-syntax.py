#!/usr/bin/env python3
from __future__ import annotations

import re
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = sorted((ROOT / "plugins").glob("*/src/**/*.java"))
if not SOURCES:
    raise SystemExit("No Java sources found")

# javac's parser-only pass below suppresses missing external Eclipse symbols;
# catch the missing JDK HashSet import that broke the 0.14.0 Tycho UI compile.
for source in SOURCES:
    code = source.read_text(encoding="utf-8")
    has_hashset_usage = re.search(r"(?<![\w.])\b(?:new\s+)?HashSet\s*<", code)
    imports_hashset = re.search(r"(?m)^import\s+java\.util\.(?:HashSet|\*)\s*;", code)
    declares_hashset = re.search(r"\bclass\s+HashSet\b", code)
    if has_hashset_usage and not (imports_hashset or declares_hashset):
        raise SystemExit(f"JAVA IMPORT VALIDATION FAILED: {source}: missing import java.util.HashSet")

syntax_patterns = [
    re.compile(r"error: ';' expected"),
    re.compile(r"error: '\)' expected"),
    re.compile(r"error: '\}' expected"),
    re.compile(r"error: illegal start"),
    re.compile(r"error: not a statement"),
    re.compile(r"error: reached end of file while parsing"),
    re.compile(r"error: class, interface, enum, or record expected"),
    re.compile(r"error: illegal escape character"),
    re.compile(r"error: unclosed character literal"),
    re.compile(r"error: unclosed string literal"),
    re.compile(r"error: illegal character"),
    re.compile(r"Syntax error on token"),
    re.compile(r"required to be final or effectively final"),
    re.compile(r"must be final or effectively final"),
]

with tempfile.TemporaryDirectory(prefix="codex-java-syntax-") as tmp:
    result = subprocess.run(
        [
            "javac",
            "--release",
            "21",
            "-proc:none",
            "-Xmaxerrs",
            "10000",
            "-d",
            str(Path(tmp) / "classes"),
            *map(str, SOURCES),
        ],
        cwd=tmp,
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        check=False,
    )

output = result.stdout
syntax_lines = [
    line for line in output.splitlines()
    if any(pattern.search(line) for pattern in syntax_patterns)
]
if syntax_lines:
    print("JAVA SYNTAX VALIDATION FAILED")
    print("\n".join(syntax_lines[:100]))
    raise SystemExit(1)

# Missing Eclipse symbols are expected without the target platform; only parser diagnostics fail this check.
print(f"JAVA SYNTAX VALIDATION PASSED: {len(SOURCES)} sources")
