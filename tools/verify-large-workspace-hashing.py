#!/usr/bin/env python3
"""Exercise genuine >512 MiB file streaming without allocating large heaps or disk blocks.

Pass --baseline-source to demonstrate that the baseline fails the exact same test.
"""
import argparse
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--baseline-source', type=Path, help='old WorkspaceChangeCapture.java for a negative control')
parser.add_argument('--max-heap', default='64m')
args = parser.parse_args()
source = args.baseline_source if args.baseline_source else root / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceChangeCapture.java'
test = root / 'standalone/smoke/WorkspaceChangeCaptureHashBudgetTestMain.java'
with tempfile.TemporaryDirectory(prefix='codex-hash-budget-classes-') as directory:
    out = Path(directory)
    tmp = out / 'tmp'
    tmp.mkdir()
    subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror', '-d', str(out), str(source), str(test)], check=True)
    result = subprocess.run(['java', '-Xmx' + args.max_heap, '-Djava.io.tmpdir=' + str(tmp), '-cp', str(out),
                            'jp.updateit.editroom.mcchappy.ui.WorkspaceChangeCaptureHashBudgetTestMain'])
    leftovers = list(tmp.glob('codex-request-snapshot-*'))
    if leftovers:
        raise SystemExit('FAIL: private request snapshots leaked: ' + str(leftovers))
    raise SystemExit(result.returncode)
