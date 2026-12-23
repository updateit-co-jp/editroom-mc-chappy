#!/usr/bin/env python3
"""Use baseline and current production code to verify unavailable-history migration.

This focused check runs the same harness against a supplied baseline source tree
and then current sources, sharing only its temporary saved history and fixture
file. It does not rebuild shared prerequisites or use a model/native UI.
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
    parser.add_argument('--baseline-root', type=Path, required=True)
    parser.add_argument('--prerequisite-root', type=Path, default=ROOT)
    args = parser.parse_args()
    prerequisite = args.prerequisite_root.resolve()
    candidates = [prerequisite / build / 'classes'
                  for build in ('.file-review-build', '.change-history-ui-build')]
    marker = 'jp/updateit/editroom/mcchappy/ui/FileChangeSupport.class'
    available = [path for path in candidates if (path / marker).is_file()]
    if not available:
        raise SystemExit('A file-review or change-history-ui prerequisite build is required.')
    review = max(available, key=lambda path: (path / marker).stat().st_mtime_ns)
    classpath = os.pathsep.join(map(str, (review, prerequisite / '.standalone-build/classes')))
    harness = ROOT / 'standalone/smoke/CapturedReviewMigrationTestMain.java'
    print('Harness SHA256:', hashlib.sha256(harness.read_bytes()).hexdigest(), flush=True)
    with tempfile.TemporaryDirectory(prefix='codex-review-migration-') as temporary:
        work = Path(temporary)
        for phase, source in [('seed', args.baseline_root.resolve()), ('verify', ROOT)]:
            production = source / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
            names = ('HistoricalReviewStore.java', 'FileChangeSupport.java',
                     'TurnChangeHistory.java', 'WorkspaceChangeCapture.java')
            sources = [production / name for name in names]
            print('Phase:', phase, 'source:', source, flush=True)
            for path in sources:
                print('Production', path.name, hashlib.sha256(path.read_bytes()).hexdigest(), flush=True)
            classes = work / (phase + '-classes')
            classes.mkdir()
            subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                            '-cp', classpath, '-d', str(classes), *map(str, sources), str(harness)], check=True)
            subprocess.run(['java', '-cp', str(classes) + os.pathsep + classpath,
                            'jp.updateit.editroom.mcchappy.ui.CapturedReviewMigrationTestMain', phase, str(work / 'fixture')], check=True)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
