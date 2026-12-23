#!/usr/bin/env python3
"""Verify captured comparisons survive bounded writer backpressure and restart.

Run verify-file-review.sh or verify-change-history-ui.py first. --source-dir can
select saved pre-fix copies of the four production files, also with .java.txt
extensions, to reproduce the failures with this exact harness. No model, network,
or native UI is used.
"""
from pathlib import Path
import argparse
import hashlib
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-dir', type=Path)
    parser.add_argument('--review-classes', type=Path,
                        help='explicit prerequisite review classes (also verifies the PowerShell build layout)')
    args = parser.parse_args()
    source = args.source_dir or ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
    marker = 'jp/updateit/editroom/mcchappy/ui/FileChangeSupport.class'
    candidates = [ROOT / build / 'classes' for build in ('.file-review-build', '.change-history-ui-build')]
    available = [path for path in candidates if (path / marker).is_file()]
    if args.review_classes:
        if not (args.review_classes / marker).is_file():
            raise SystemExit('Requested review classes do not contain FileChangeSupport.class.')
        available = [args.review_classes]
    if not available:
        raise SystemExit('Run tools/verify-file-review.sh or tools/verify-change-history-ui.py first.')
    classes = max(available, key=lambda path: (path / marker).stat().st_mtime_ns)
    classpath = os.pathsep.join(map(str, (classes, ROOT / '.standalone-build/classes')))
    production = []
    for name in ('HistoricalReviewStore.java', 'FileChangeSupport.java',
                 'TurnChangeHistory.java', 'WorkspaceChangeCapture.java'):
        path = source / name
        if not path.is_file():
            path = source / (name + '.txt')
        production.append((name, path.read_bytes()))
    harness = ROOT / 'standalone/smoke/CapturedReviewPersistenceTestMain.java'
    print('Prerequisite classes:', classes, flush=True)
    print('Harness SHA256:', hashlib.sha256(harness.read_bytes()).hexdigest(), flush=True)
    for name, contents in production:
        print('Production', name, hashlib.sha256(contents).hexdigest(), flush=True)
    with tempfile.TemporaryDirectory(prefix='codex-captured-review-persistence-') as temporary:
        inputs = []
        for name, contents in production:
            path = Path(temporary) / name
            path.write_bytes(contents)
            inputs.append(path)
        subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-cp', classpath, '-d', temporary, *map(str, inputs), str(harness)], check=True)
        return subprocess.run(['java', '-cp', temporary + os.pathsep + classpath,
                               'jp.updateit.editroom.mcchappy.ui.CapturedReviewPersistenceTestMain']).returncode


if __name__ == '__main__':
    raise SystemExit(main())
