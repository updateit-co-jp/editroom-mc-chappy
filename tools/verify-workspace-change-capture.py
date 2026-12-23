#!/usr/bin/env python3
"""Compile the production filesystem capture and exercise real native file writes."""
from pathlib import Path
import argparse
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--baseline-root", type=Path,
                    help="Compile an unchanged release's scanner against the shared default-limit regression")
parser.add_argument("--regression-only", action="store_true", help="Run only the 80 MiB / 49 changed files regression")
parser.add_argument("--max-heap", default="512m", help="JVM heap bound (default: 512m; the spool defaults to memory, so the 80 MiB regression holds its originals on the heap)")
args = parser.parse_args()
source_root = args.baseline_root.resolve() if args.baseline_root else ROOT
with tempfile.TemporaryDirectory(prefix="codex-workspace-capture-classes-") as output:
    temporary = Path(output) / "isolated-tmp"
    temporary.mkdir()
    test_source = ROOT / "standalone/smoke/WorkspaceChangeCaptureTestMain.java"
    test_class = "WorkspaceChangeCaptureTestMain"
    if args.baseline_root or args.regression_only:
        # This exact method is also exercised by the full suite. It uses only
        # the pre-existing public-to-this-package API, so a baseline failure is
        # a behavioral reproduction, never a compile failure from new APIs.
        method = test_source.read_text().split("// BEGIN BASELINE_COMPATIBLE_LARGE_WORKSPACE\n", 1)[1]
        method = method.split("// END BASELINE_COMPATIBLE_LARGE_WORKSPACE", 1)[0]
        test_class = "WorkspaceChangeCaptureLargeRegression"
        generated = Path(output) / (test_class + ".java")
        generated.write_text("package jp.updateit.editroom.mcchappy.ui;\nimport java.nio.file.*;\n"
                             "import java.nio.charset.*;\nimport java.util.*;\n"
                             "public final class " + test_class + " {\n" + method
                             + "public static void main(String[] args) throws Exception {\n"
                             + "Path root = Files.createTempDirectory(\"large-workspace-\").toRealPath();\n"
                             + "try { largeWorkspace(root); } finally {\n"
                             + "try (var paths = Files.walk(root)) {\n"
                             + "for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);\n"
                             + "}}\nSystem.out.println(\"PASS: default-limit 80 MiB / 49 source comparison regression\");\n}}\n")
        test_source = generated
    subprocess.run([
        "javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
        "-d", output,
        str(source_root / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceChangeCapture.java"),
        str(test_source),
    ], check=True)
    result = subprocess.run(["java", "-Xmx" + args.max_heap, "-Djava.io.tmpdir=" + str(temporary),
                             "-cp", output, "jp.updateit.editroom.mcchappy.ui." + test_class])
    leftovers = list(temporary.glob("codex-request-snapshot-*"))
    if leftovers:
        raise SystemExit("FAIL: request snapshot directories leaked: " + str(leftovers))
    raise SystemExit(result.returncode)
