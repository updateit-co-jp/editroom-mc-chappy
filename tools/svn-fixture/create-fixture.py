#!/usr/bin/env python3
"""Create isolated development repositories; never used by the shipped plugin."""
import json
import pathlib
import shutil
import subprocess
import sys


def create(root):
    svn = shutil.which('svn')
    admin = shutil.which('svnadmin')
    if not svn or not admin:
        raise RuntimeError('Development tests require svn and svnadmin')
    root = pathlib.Path(root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    repo, wc = root / 'repo', root / 'wc'
    if repo.exists() or wc.exists():
        raise RuntimeError('Fixture destination must be empty')
    def run(*args):
        subprocess.run(args, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    run(admin, 'create', str(repo))
    run(svn, 'checkout', repo.as_uri(), str(wc))
    (wc / '日本語 a@b.txt').write_text('first line\nsecond line\n', encoding='utf-8')
    run(svn, 'add', '--', str(wc / '日本語 a@b.txt') + '@')
    run(svn, 'propset', 'test:property', 'value', '--', str(wc / '日本語 a@b.txt') + '@')
    run(svn, 'commit', '-m', 'fixture initial revision', '--', str(wc))
    run(svn, 'update', str(wc))
    (wc / '日本語 a@b.txt').write_text('first line\nchanged line\n', encoding='utf-8')
    return {'svn': svn, 'repository': str(repo), 'workingCopy': str(wc)}

def create_branches(root):
    """V2 remains at r2 while trunk changes at r3 and renames a file at r4."""
    svn, admin = shutil.which('svn'), shutil.which('svnadmin')
    if not svn or not admin:
        raise RuntimeError('Development tests require svn and svnadmin')
    root = pathlib.Path(root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    repo, seed, branch = root / 'repo', root / 'seed', root / 'V2'
    def run(*args):
        subprocess.run(args, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    run(admin, 'create', str(repo))
    run(svn, 'checkout', repo.as_uri(), str(seed))
    trunk = seed / 'trunk'
    trunk.mkdir()
    (seed / 'branches').mkdir()
    name = '日本語 a@b.txt'
    (trunk / name).write_text('trunk before\n', encoding='utf-8')
    (trunk / 'deleted.txt').write_text('historical deleted content\n', encoding='utf-8')
    run(svn, 'add', str(trunk), str(seed / 'branches'))
    run(svn, 'propset', 'test:property', 'before', '--', str(trunk / name) + '@')
    run(svn, 'commit', '-m', 'trunk initial', str(seed))
    run(svn, 'copy', repo.as_uri() + '/trunk', repo.as_uri() + '/branches/V2', '-m', 'create V2 branch')
    run(svn, 'checkout', repo.as_uri() + '/branches/V2', str(branch))
    (trunk / name).write_text('trunk after r3\n', encoding='utf-8')
    (trunk / 'added.txt').write_text('added in r3\n', encoding='utf-8')
    run(svn, 'add', str(trunk / 'added.txt'))
    run(svn, 'delete', str(trunk / 'deleted.txt'))
    run(svn, 'propset', 'test:property', 'after', '--', str(trunk / name) + '@')
    run(svn, 'commit', '-m', 'trunk-only r3 change', str(trunk))
    run(svn, 'move', '--', str(trunk / name) + '@', str(trunk / 'renamed.txt'))
    run(svn, 'commit', '-m', 'rename trunk file at r4', str(trunk))
    return {'svn': svn, 'repository': str(repo), 'workingCopy': str(branch), 'seed': str(seed)}

def create_added(root):
    """A working copy with a file, a copy and a replacement that are not committed yet."""
    svn, admin = shutil.which('svn'), shutil.which('svnadmin')
    root = pathlib.Path(root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    repo, wc = root / 'repo', root / 'wc'
    def run(*args):
        subprocess.run(args, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    run(admin, 'create', str(repo))
    run(svn, 'checkout', repo.as_uri(), str(wc))
    for name in ('source.txt', 'replaced.txt'):
        (wc / name).write_text('committed\n', encoding='utf-8')
        run(svn, 'add', str(wc / name))
    run(svn, 'commit', '-m', 'fixture initial revision', str(wc))
    (wc / '追加 a@b.txt').write_text('added\n', encoding='utf-8')
    run(svn, 'add', '--', str(wc / '追加 a@b.txt') + '@')
    run(svn, 'copy', str(wc / 'source.txt'), str(wc / 'copied.txt'))
    run(svn, 'delete', str(wc / 'replaced.txt'))
    (wc / 'replaced.txt').write_text('new\n', encoding='utf-8')
    run(svn, 'add', str(wc / 'replaced.txt'))
    return {'svn': svn, 'repository': str(repo), 'workingCopy': str(wc)}

if __name__ == '__main__':
    print(json.dumps(create(sys.argv[1]), ensure_ascii=False))
