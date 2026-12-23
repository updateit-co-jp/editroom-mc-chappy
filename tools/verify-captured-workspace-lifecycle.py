#!/usr/bin/env python3
"""Verify capture cleanup and streamed durable comparisons with a 64 MiB heap.

Build core/UI runtime prerequisites and either verify-file-review.sh or
verify-change-history-ui.py first. Optional --prerequisite-root points to a
separate prerequisite build, keeping concurrent test compilations isolated.
Actual production coordinator, tracker, scanner and persistence are compiled
fresh; only unrelated Eclipse API adapters and core classes are prerequisites.
No model, network or native UI is used.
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
    parser.add_argument('--prerequisite-root', type=Path)
    parser.add_argument('--review-classes', type=Path)
    args = parser.parse_args()
    prerequisite = (args.prerequisite_root or ROOT).resolve()
    marker = 'jp/updateit/editroom/mcchappy/ui/FileChangeSupport.class'
    candidates = [prerequisite / build / 'classes'
                  for build in ('.file-review-build', '.change-history-ui-build')]
    available = [path for path in candidates if (path / marker).is_file()]
    if args.review_classes:
        available = [args.review_classes.resolve()]
    if not available:
        raise SystemExit('Run verify-file-review.sh or verify-change-history-ui.py first.')
    review = max(available, key=lambda path: (path / marker).stat().st_mtime_ns)
    classpaths = [prerequisite / '.ui-runtime-build/classes', review,
                  prerequisite / '.standalone-build/classes']
    for classes, required in zip(classpaths, ('jp/updateit/editroom/mcchappy/ui/CodexTurnCoordinator.class', marker,
                                             'jp/updateit/editroom/mcchappy/core/ProjectScope.class')):
        if not (classes / required).is_file():
            raise SystemExit(f'Missing prerequisite {classes / required}')
    production = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
    names = ('CodexTurnCoordinator.java', 'CodexFileChangeTracker.java', 'FileChangeSupport.java',
             'TurnChangeHistory.java', 'HistoricalReviewStore.java', 'WorkspaceChangeCapture.java')
    sources = [production / name for name in names]
    harness = ROOT / 'standalone/smoke/CapturedWorkspaceLifecycleTestMain.java'
    print('Harness SHA256:', hashlib.sha256(harness.read_bytes()).hexdigest(), flush=True)
    for path in sources:
        print('Production', path.name, hashlib.sha256(path.read_bytes()).hexdigest(), flush=True)
    with tempfile.TemporaryDirectory(prefix='codex-capture-lifecycle-classes-') as temporary:
        classpath = os.pathsep.join(map(str, classpaths))
        subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-cp', classpath, '-d', temporary, *map(str, sources), str(harness)], check=True)
        return subprocess.run(['java', '-Xmx64m', '-cp', temporary + os.pathsep + classpath,
                               'jp.updateit.editroom.mcchappy.ui.CapturedWorkspaceLifecycleTestMain']).returncode


if __name__ == '__main__':
    raise SystemExit(main())
