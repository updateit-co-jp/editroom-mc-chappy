#!/usr/bin/env python3
"""Create isolated development repositories; never used by the shipped plugin."""
import contextlib
import json
import pathlib
import shlex
import shutil
import socket
import subprocess
import sys
import time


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

def create_blame(root):
    """Files whose second line changed in r2, plus svn wrappers that commit or update right after blame."""
    svn, admin = shutil.which('svn'), shutil.which('svnadmin')
    root = pathlib.Path(root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    repo, wc, other = root / 'repo', root / 'wc', root / 'other'
    def run(*args):
        subprocess.run(args, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    run(admin, 'create', str(repo))
    run(svn, 'checkout', repo.as_uri(), str(wc))
    contents = {'ls': 'a\u2028a\n{}\nc\n', 'ps': 'a\u2029a\n{}\nc\n', 'nel': 'a\u0085a\n{}\nc\n', 'vt': 'a\va\n{}\nc\n',
                'ff': 'a\f\n{}\nc\n', 'cr': 'a\r{}\nc\n', 'crlf': 'a\r\n{}\r\nc\r\n', 'plain': 'a\n{}\nc\n', 'unterminated': 'a\n{}\nc',
                'eucjp': 'aあ\n{}\nc\n', 'peg': 'p\nq\ns\n'}
    for revision, line in enumerate(('b1', 'b2'), 1):
        for name, content in contents.items():
            (wc / f'{name}.txt').write_bytes(content.format(line).encode())
        if revision == 1:
            (wc / 'empty.txt').write_bytes(b'')
            (wc / 'utf16.txt').write_bytes('x\ny\n'.encode('utf-16-le'))
            (wc / 'crlf').mkdir()
            (wc / 'crlf/utf16.txt').write_bytes('x\r\ny\r\n'.encode('utf-16-le'))
            # The low byte of U+4E0A is LF.
            (wc / 'crlf/utf16be.txt').write_bytes('x\u4e0a\ny\nz\n'.encode('utf-16-be'))
            (wc / 'race.txt').write_bytes(b'r1\n')
            run(svn, 'add', *(str(path) for path in sorted(wc.glob('*.txt'))), str(wc / 'crlf'))
            # SVN annotates UTF-16 only when it is declared as text.
            run(svn, 'propset', 'svn:mime-type', 'text/plain;charset=UTF-16LE', str(wc / 'utf16.txt'), str(wc / 'crlf/utf16.txt'), str(wc / 'crlf/utf16be.txt'))
        run(svn, 'commit', '-m', f'r{revision}', str(wc))
    for revision, year in ((1, 2020), (2, 2021)):
        date = root / 'date'
        date.write_text(f'{year}-01-01T00:00:00.000000Z')
        run(admin, 'setrevprop', str(repo), '-r', str(revision), 'svn:date', str(date))
    run(svn, 'update', str(wc))
    run(svn, 'checkout', repo.as_uri(), str(other))
    # The race happens on every run instead of depending on timing.
    commit = root / 'commit.sh'
    commit.write_text(f"""#!/bin/sh
set -e
cd {shlex.quote(str(other))}
next=$(($({svn} info --show-item revision {repo.as_uri()}) + 1))
{{ echo "r$next"; cat race.txt; }} > race.new
mv race.new race.txt
{svn} commit -q -m "r$next" race.txt
""")
    mucc, uri = shutil.which('svnmucc'), repo.as_uri()
    replace = f'{mucc} -m replace rm {uri}/peg.txt cp 2 {uri}/plain.txt {uri}/peg.txt'
    wrappers = {}
    for name, action in {'replacing': replace,
                         'committing': f'sh {shlex.quote(str(commit))}',
                         'updating': f'sh {shlex.quote(str(commit))} && {svn} update -q {shlex.quote(str(wc))}'}.items():
        wrapper = root / name
        wrapper.write_text(f"""#!/bin/sh
{svn} "$@"
status=$?
case " $* " in *" blame "*) {{ {action}; }} >&2 || exit 1;; esac
exit $status
""")
        wrapper.chmod(0o755)
        wrappers[name] = str(wrapper)
    # Commits just before blame starts, after its revision range was determined.
    first = root / 'committing-first'
    first.write_text(f"""#!/bin/sh
case " $* " in *" blame "*) sh {shlex.quote(str(commit))} >&2 || exit 1;; esac
exec {svn} "$@"
""")
    first.chmod(0o755)
    return {'svn': svn, 'workingCopy': str(wc), 'url': repo.as_uri() + '/race.txt', **wrappers}

@contextlib.contextmanager
def serve(root):
    """A loopback svnserve that rejects anonymous reads."""
    svn, admin, server = (shutil.which(name) for name in ('svn', 'svnadmin', 'svnserve'))
    root = pathlib.Path(root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    repo, wc = root / 'repo', root / 'wc'
    subprocess.run([admin, 'create', str(repo)], check=True)
    (repo / 'conf/svnserve.conf').write_text('[general]\nanon-access = none\nauth-access = write\npassword-db = passwd\n')
    (repo / 'conf/passwd').write_text('[users]\nfixture = fixture-password\n')
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
    process = subprocess.Popen([server, '--daemon', '--foreground', '--listen-host', '127.0.0.1', '--listen-port', str(port), '--root', str(root)])
    try:
        for _ in range(100):
            try:
                socket.create_connection(('127.0.0.1', port), 1).close()
                break
            except OSError:
                time.sleep(0.05)
        url = f'svn://127.0.0.1:{port}/repo'
        login = ['--non-interactive', '--no-auth-cache', '--username', 'fixture', '--password', 'fixture-password']
        subprocess.run([svn, 'checkout', '-q', *login, url, str(wc)], check=True)
        (wc / 'secret.txt').write_text('secret\n')
        subprocess.run([svn, 'add', '-q', str(wc / 'secret.txt')], check=True)
        subprocess.run([svn, 'commit', '-q', '-m', 'r1', *login, str(wc)], check=True)
        yield {'url': url + '/secret.txt', 'workingCopy': str(wc)}
    finally:
        process.terminate()
        process.wait()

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
