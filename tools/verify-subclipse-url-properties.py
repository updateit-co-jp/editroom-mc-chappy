#!/usr/bin/env python3
"""Native Linux x64 acceptance with an editroom-subclipse unified p2 ZIP.

Run with the actual candidate: python3 tools/verify-subclipse-url-properties.py /path/to/candidate.zip
Requires JDK 21, svn, svnadmin and the system dependencies of bundled JavaHL.
Only Eclipse's bundle lifecycle is stubbed; client operations use the real JNI adapter.
"""
import io
import os
import pathlib
import platform
import subprocess
import sys
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
STUBS = {
    'org/eclipse/core/runtime/Platform.java': '''package org.eclipse.core.runtime;
public final class Platform {
    private static org.osgi.framework.Bundle bundle;
    public static void install(org.osgi.framework.Bundle value) { bundle = value; }
    public static org.osgi.framework.Bundle getBundle(String id) {
        return id.equals("jp.updateit.subclipse.core") ? bundle : null;
    }
}''',
    'org/osgi/framework/Bundle.java': '''package org.osgi.framework;
public final class Bundle {
    public static final int START_TRANSIENT = 1;
    public void start(int mode) { }
    public Class<?> loadClass(String name) throws ClassNotFoundException { return Class.forName(name); }
    public String getVersion() { return "native fixture"; }
}''',
    'jp/updateit/subclipse/core/SVNProviderPlugin.java': '''package jp.updateit.subclipse.core;
public final class SVNProviderPlugin {
    public static Object client;
    public static SVNProviderPlugin getPlugin() { return new SVNProviderPlugin(); }
    public Object getSVNClient() { return client; }
    public Manager getSVNClientManager() { return new Manager(); }
    public static final class Manager { public void returnSVNClient(Object adapter) { } }
}''',
}


def unpack_bundle(site, prefix, dest):
    entries = [name for name in site.namelist() if name.startswith('plugins/' + prefix + '_') and name.endswith('.jar')]
    if len(entries) != 1:
        raise AssertionError(f'Expected exactly one bundle for {prefix}: {entries}')
    with zipfile.ZipFile(io.BytesIO(site.read(entries[0]))) as jar:
        for entry in jar.infolist():
            path = pathlib.PurePosixPath(entry.filename)
            if path.is_absolute() or '..' in path.parts or '\\' in entry.filename or ':' in entry.filename:
                raise AssertionError(f'Invalid archive member: {entry.filename}')
        jar.extractall(dest)


def run_fixture(site_path, work):
    env = os.environ.copy()
    scratch = work / 'tmp'
    scratch.mkdir()
    home = work / 'home'
    home.mkdir()
    svn_config = work / 'svn-config'
    env.update(HOME=str(home),
               TMPDIR=str(scratch), TMP=str(scratch), TEMP=str(scratch),
               LC_ALL='C.UTF-8', LANG='C.UTF-8', JAVA_TOOL_OPTIONS=f'-Djava.io.tmpdir={scratch} -Duser.home={home} -XX:-UsePerfData -Xmx480m -XX:ActiveProcessorCount=2')
    with zipfile.ZipFile(site_path) as site:
        for prefix, name in [('jp.updateit.subclipse.javahl', 'host'), ('org.tigris.subversion.clientadapter', 'adapter'),
                             ('jp.updateit.subclipse.javahl.linux.x86_64', 'fragment')]:
            unpack_bundle(site, prefix, work / name)
    native = work / 'fragment/native'
    env['LD_LIBRARY_PATH'] = str(native) + (os.pathsep + env['LD_LIBRARY_PATH'] if env.get('LD_LIBRARY_PATH') else '')

    def cmd(*args, capture=False):
        if args[0] == 'svn':
            args = ('svn', '--non-interactive', '--config-dir', str(svn_config), *args[1:])
        result = subprocess.run([str(arg) for arg in args], env=env, cwd=work, check=True,
                                stdout=subprocess.PIPE if capture else None, timeout=90)
        return result.stdout

    seed = work / 'seed'
    (seed / 'old-dir').mkdir(parents=True)
    for name, data in {'old-file.txt': 'original\n', 'old-dir/child.txt': 'directory child\n',
                       'plain-delete.txt': 'plain\n', 'property-only.txt': 'property only\n'}.items():
        (seed / name).write_text(data, encoding='utf-8')
    repo, wc = work / 'repo', work / 'wc'
    url = repo.as_uri()
    cmd('svnadmin', 'create', repo)
    cmd('svn', 'import', '-q', seed, url, '-m', 'initial tree')
    cmd('svn', 'checkout', '-q', url, wc)
    for name, value in {'old-file.txt': 'before', 'old-dir': 'before-dir', 'old-dir/child.txt': 'before-child',
                        'property-only.txt': 'old-only'}.items():
        cmd('svn', 'propset', 'test:property', value, wc / name)
    cmd('svn', 'propset', 'test:empty', '', wc / 'old-file.txt')
    cmd('svn', 'commit', '-q', wc, '-m', 'initial properties')
    for old, new in [('old-file.txt', 'new-file.txt'), ('old-dir', 'new-dir')]:
        cmd('svn', 'move', wc / old, wc / new)
    for name, value in {'new-file.txt': 'after', 'new-dir': 'after-dir', 'new-dir/child.txt': 'after-child',
                        'property-only.txt': 'new-only'}.items():
        cmd('svn', 'propset', 'test:property', value, wc / name)
    cmd('svn', 'delete', wc / 'plain-delete.txt')
    (wc / 'plain-add.txt').write_text('new plain\n', encoding='utf-8')
    cmd('svn', 'add', wc / 'plain-add.txt')
    cmd('svn', 'commit', '-q', wc, '-m', 'changes')
    (work / 'cli.patch').write_bytes(cmd('svn', 'diff', '-r2:3', url, capture=True))
    for ignore, filename in [(False, 'cli-summary.xml'), (True, 'cli-no-props.xml')]:
        # The CLI XML summary has props=none for added/deleted nodes, even with properties.
        (work / filename).write_bytes(cmd('svn', 'diff', '--summarize', '--xml',
                                           *(['--ignore-properties'] if ignore else []), '-r2:3', url, capture=True))

    sources = list((ROOT / 'plugins/jp.updateit.editroom.mcchappy.core/src').rglob('*.java'))
    sources += [ROOT / 'plugins/jp.updateit.editroom.mcchappy.svn.cli/src/jp/updateit/editroom/mcchappy/svn/cli/SubclipseBackend.java',
                ROOT / 'standalone/smoke/SvnJavaHLUrlPropertiesTestMain.java']
    for name, text in STUBS.items():
        path = work / 'stubs' / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf-8')
        sources.append(path)
    cp = os.pathsep.join([str(work / 'adapter'), str(work / 'adapter/lib/*'),
                          str(work / 'host'), str(work / 'host/lib/*')])
    classes = work / 'classes'
    args = work / 'sources.txt'
    args.write_text('\n'.join('"' + str(source) + '"' for source in sources), encoding='utf-8')
    cmd('javac', '--release', '21', '-encoding', 'UTF-8', '-cp', cp, '-d', classes, '@' + str(args))
    youngest = cmd('svnlook', 'youngest', repo, capture=True)
    status = cmd('svn', 'status', wc, capture=True)
    cmd('java', '-Djava.library.path=' + str(native), '-cp', str(classes) + os.pathsep + cp,
        'jp.updateit.editroom.mcchappy.svn.cli.SvnJavaHLUrlPropertiesTestMain', wc, url)
    if youngest != cmd('svnlook', 'youngest', repo, capture=True) or status != cmd('svn', 'status', wc, capture=True):
        raise AssertionError('read operations changed SVN')


if __name__ == '__main__':
    if len(sys.argv) != 2 or platform.system() != 'Linux' or platform.machine() != 'x86_64':
        raise SystemExit(__doc__)
    with tempfile.TemporaryDirectory(prefix='mc-javahl-url-properties-') as temp:
        run_fixture(pathlib.Path(sys.argv[1]).resolve(), pathlib.Path(temp).resolve())
