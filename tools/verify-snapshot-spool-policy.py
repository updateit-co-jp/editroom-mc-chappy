#!/usr/bin/env python3
"""Prove a small source edit survives unrelated binary/bulk files in the request spool.

Pass --baseline-source to run the same test against an older WorkspaceChangeCapture.java
(the newer Limits/StorageMode API will then fail to compile, which is the expected signal).
"""
import argparse
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--baseline-source', type=Path, help='older WorkspaceChangeCapture.java')
parser.add_argument('--max-heap', default='128m')
args = parser.parse_args()
source = args.baseline_source if args.baseline_source else root / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceChangeCapture.java'
test = root / 'standalone/smoke/WorkspaceChangeCaptureSpoolPolicyTestMain.java'
with tempfile.TemporaryDirectory(prefix='codex-spool-policy-classes-') as directory:
    out = Path(directory)
    tmp = out / 'tmp'
    tmp.mkdir()
    subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror', '-d', str(out),
                    str(source), str(test)], check=True)
    result = subprocess.run(['java', '-Xmx' + args.max_heap, '-Djava.io.tmpdir=' + str(tmp), '-cp', str(out),
                            'jp.updateit.editroom.mcchappy.ui.WorkspaceChangeCaptureSpoolPolicyTestMain'])
    leftovers = list(tmp.glob('codex-request-snapshot-*')) + list(tmp.glob('codex-spool-policy-*'))
    if leftovers:
        raise SystemExit('FAIL: private snapshot storage leaked: ' + str(leftovers))
    raise SystemExit(result.returncode)
