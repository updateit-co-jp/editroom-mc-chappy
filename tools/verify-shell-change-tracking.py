#!/usr/bin/env python3
"""Actual coordinator/tracker shell mutation integration regression.

Build core/UI runtime prerequisites and either verify-file-review.sh or
verify-change-history-ui.py first.
--baseline-root compiles the identical harness with v0.15.3 production sources;
its nonzero exit demonstrates the pre-fix failures. No model or network is used.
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
    parser.add_argument('--baseline-root', type=Path)
    parser.add_argument('--prepare', action='store_true', help='run the prerequisite shell scripts (Unix)')
    parser.add_argument('--review-classes', type=Path,
                        help='use this review prerequisite classes directory instead of automatic selection')
    args = parser.parse_args()
    source = (args.baseline_root or ROOT).resolve()
    if args.prepare:
        for script in ('verify-core.sh', 'verify-ui-runtime.sh', 'verify-file-review.sh'):
            subprocess.run(['sh', str(source / 'tools' / script)], check=True)
    review_marker = 'jp/updateit/editroom/mcchappy/ui/FileChangeSupport.class'
    if args.review_classes:
        review_classes = args.review_classes.resolve()
    else:
        review_builds = [source / name / 'classes'
                         for name in ('.file-review-build', '.change-history-ui-build')]
        available = [path for path in review_builds if (path / review_marker).is_file()]
        if not available:
            raise SystemExit('Missing review prerequisite; run verify-file-review.sh or verify-change-history-ui.py.')
        review_classes = max(available, key=lambda path: (path / review_marker).stat().st_mtime_ns)
    classpaths = [source / '.ui-runtime-build/classes', review_classes,
                  source / '.standalone-build/classes']
    for classes, marker in zip(classpaths, ('jp/updateit/editroom/mcchappy/ui/CodexTurnCoordinator.class',
                                          review_marker,
                                          'jp/updateit/editroom/mcchappy/core/ProjectScope.class')):
        if not (classes / marker).is_file():
            raise SystemExit(f'Missing prerequisite {classes / marker}; build the core/UI runtime and review prerequisites.')
    production = source / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
    names = ['CodexTurnCoordinator.java', 'CodexFileChangeTracker.java', 'FileChangeSupport.java',
             'TurnChangeHistory.java', 'HistoricalReviewStore.java']
    if (production / 'WorkspaceChangeCapture.java').exists():
        names.append('WorkspaceChangeCapture.java')
    harness = ROOT / 'standalone/smoke/ShellChangeTrackingTestMain.java'
    sources = [production / name for name in names] + [harness]
    print('Source root:', source, flush=True)
    print('Review prerequisite:', review_classes, flush=True)
    print('Harness SHA256:', hashlib.sha256(harness.read_bytes()).hexdigest(), flush=True)
    for path in sources[:-1]:
        print('Production', path.name, hashlib.sha256(path.read_bytes()).hexdigest(), flush=True)
    with tempfile.TemporaryDirectory(prefix='codex-shell-integration-') as temporary:
        classpath = os.pathsep.join(map(str, classpaths))
        subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-cp', classpath, '-d', temporary, *map(str, sources)], check=True)
        command = ['java', '-cp', temporary + os.pathsep + classpath,
                   'jp.updateit.editroom.mcchappy.ui.ShellChangeTrackingTestMain']
        # The recorded App Server trace is kept in the development repository only.
        recording = ROOT / 'verification/producer-shell-only-0.15.4'
        if recording.is_dir():
            command.append(str(recording))
        else:
            print('SKIPPED: replay of the recorded App Server trace (recording not included)', flush=True)
        result = subprocess.run(command)
        return result.returncode


if __name__ == '__main__':
    raise SystemExit(main())
