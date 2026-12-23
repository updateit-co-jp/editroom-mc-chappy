#!/usr/bin/env python3
"""Generate independent GNU diff patches and compare exact production-code endpoints.

Requires JDK 21 and GNU diff (DIFF may name its executable). No Eclipse doubles are
used: only the actual three pure production comparison classes are compiled.
Seed 732597 / 1000 cases reproduce the independent v0.15.2 release audit. Optional
--output-dir preserves every case as base64 TSV and readable JSON for diagnosis.
"""
from pathlib import Path
import argparse
import base64
import json
import os
import random
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent.parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--seed", type=int, default=732597)
parser.add_argument("--cases", type=int, default=1000)
parser.add_argument("--output-dir", type=Path)
args = parser.parse_args()
diff_command = shutil.which(os.environ.get("DIFF", "diff"))
if diff_command is None:
    parser.error("GNU diff is required for the independent fixture generator")
if args.cases < 1:
    parser.error("--cases must be positive")


def generate(directory):
    rng = random.Random(args.seed)
    before_file, after_file = directory / "before", directory / "after"
    rows, complete = [], []
    for case in range(args.cases):
        lines = [
            "line" + str(index) + "-" + rng.choice(["one", "two", "+++ tricky", "--- header", "\r", ""])
            + rng.choice(["\n", "\r\n"])
            for index in range(rng.randrange(0, 26))
        ]
        if lines and rng.randrange(3) == 0:
            lines[-1] = lines[-1].rstrip("\n")
        current = "".join(lines)
        original = current
        fields, operations = [current], []
        for step in range(rng.randrange(2, 7)):
            lines = [line + "\n" for line in current.split("\n")[:-1]] + (
                [current.split("\n")[-1]] if not current.endswith("\n") and current else [])
            for edit in range(rng.randrange(1, 4)):
                at = rng.randrange(len(lines) + 1)
                drop = min(rng.randrange(0, 4), len(lines) - at)
                inserted = [
                    "case" + str(case) + "s" + str(step) + "e" + str(edit) + "n" + str(number)
                    + rng.choice(["\n", "\r\n"])
                    for number in range(rng.randrange(0, 4))
                ]
                lines[at:at + drop] = inserted
            target = "".join(lines)
            if target and rng.randrange(4) == 0:
                target = target.rstrip("\n")
            if target == current:
                continue
            before_file.write_bytes(current.encode("utf-8"))
            after_file.write_bytes(target.encode("utf-8"))
            context = rng.choice([0, 1, 3])
            result = subprocess.run([
                diff_command, "-U", str(context), "--label", "a/test.txt", "--label", "b/test.txt",
                str(before_file), str(after_file),
            ], stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
            if result.returncode != 1:
                raise RuntimeError("GNU diff did not produce a normal changed-file result: "
                                   + result.stderr.decode("utf-8", errors="replace"))
            patch = result.stdout.decode("utf-8")
            fields += [target, patch]
            operations.append({"after": target, "diff": patch, "context": context})
            current = target
        rows.append(str(case) + "\t" + "\t".join(base64.b64encode(value.encode("utf-8")).decode("ascii")
                                                  for value in fields))
        complete.append({"id": case, "before": original, "operations": operations, "after": current})
    (directory / "cases.tsv").write_text("\n".join(rows) + "\n", encoding="utf-8")
    (directory / "cases.json").write_text(json.dumps({"seed": args.seed, "cases": complete}, ensure_ascii=False,
                                                   indent=2) + "\n", encoding="utf-8")


with tempfile.TemporaryDirectory(prefix="codex-native-diff-chains-") as temporary:
    build = Path(temporary)
    cases_directory = args.output_dir.resolve() if args.output_dir else build
    cases_directory.mkdir(parents=True, exist_ok=True)
    generate(cases_directory)
    classes = build / "classes"
    classes.mkdir()
    sources = [
        ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/UnifiedDiffApplier.java",
        ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/HistoricalFileReview.java",
        ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnReviewComposer.java",
        ROOT / "standalone/smoke/NativeDiffChainsTestMain.java",
    ]
    subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
                    "-d", str(classes), *map(str, sources)], check=True)
    print("Independent GNU diff generator: seed=" + str(args.seed) + " cases=" + str(args.cases), flush=True)
    result = subprocess.run(["java", "-cp", str(classes), "jp.updateit.editroom.mcchappy.ui.NativeDiffChainsTestMain",
                             str(cases_directory / "cases.tsv")], check=False)
    raise SystemExit(result.returncode)
