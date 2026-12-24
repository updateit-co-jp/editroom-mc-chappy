#!/usr/bin/env python3
"""Development-only native transport acceptance. Does not certify other backends."""
import importlib.util
import json
import os
import pathlib
import subprocess
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location('fixture', ROOT / 'tools/svn-fixture/create-fixture.py')
fixture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixture)
classes = ROOT / '.standalone-build/classes'
subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror', '-cp', str(classes), '-d', str(classes), str(ROOT / 'standalone/smoke/SvnCliProcessTestMain.java')], check=True)
with tempfile.TemporaryDirectory(prefix='codex-svn-fixture-') as temp:
    config = fixture.create(temp)
    # Exercise the actual product backend as well as the transport. Replace only
    # Eclipse runtime resolution, never CLI argument construction, parsing or formatting.
    work = pathlib.Path(temp) / 'backend-test'
    sources = {
        'org/eclipse/core/runtime/Platform.java': 'package org.eclipse.core.runtime; public final class Platform { public static String getOS(){return "test";} }',
        'org/osgi/framework/Bundle.java': 'package org.osgi.framework; public interface Bundle {}',
        'jp/updateit/editroom/mcchappy/svn/cli/SvnCliRuntime.java': '''package jp.updateit.editroom.mcchappy.svn.cli;
import java.nio.file.Path;
import jp.updateit.editroom.mcchappy.core.svn.*;
final class SvnCliRuntime {
 static Path selected;
 SvnCliRuntime(org.osgi.framework.Bundle bundle){}
 Path executable(){return selected;}
 SvnAvailability availability(){return new SvnAvailability(true,"fixture","");}
 SvnCliInstaller installer(){throw new UnsupportedOperationException("No installation in transport tests");}
}''',
    }
    backend_sources = []
    for name, source in sources.items():
        path = work / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source, encoding='utf-8')
        backend_sources.append(str(path))
    backend_sources += [str(ROOT / name) for name in (
        'plugins/jp.updateit.editroom.mcchappy.svn.cli/src/jp/updateit/editroom/mcchappy/svn/cli/SvnCliBackend.java',
        'standalone/smoke/SvnCliBackendTestMain.java',
        'standalone/smoke/SvnRepositoryReadTestMain.java',
        'standalone/smoke/SvnBlameAlignmentTestMain.java',
    )]
    backend_classes = work / 'classes'
    subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror', '-cp', str(classes),
                    '-d', str(backend_classes), *backend_sources], check=True)
    repo = config['repository']
    def snapshot():
        import xml.etree.ElementTree as ET
        # svnadmin dump property order may differ between processes. Compare
        # the actual revision, tree, file bytes and properties semantically.
        youngest = subprocess.check_output(['svnlook', 'youngest', repo])
        tree = subprocess.check_output(['svnlook', 'tree', '--full-paths', repo])
        content = subprocess.check_output(['svnlook', 'cat', repo, '日本語 a@b.txt'])
        prop = subprocess.check_output(['svnlook', 'propget', repo, 'test:property', '日本語 a@b.txt'])
        # svn emits XML attributes in hash order; C14N sorts them so only real status changes differ.
        status = ET.canonicalize(subprocess.check_output([config['svn'], 'status', '--xml', config['workingCopy']]).decode('utf-8'), strip_text=True)
        return youngest, tree, content, prop, status
    before = snapshot()
    subprocess.run(['java', '-cp', str(classes), 'jp.updateit.editroom.mcchappy.core.svn.SvnCliProcessTestMain', config['svn'], config['workingCopy']], check=True)
    subprocess.run(['java', '-cp', os.pathsep.join((str(backend_classes), str(classes))),
                    'jp.updateit.editroom.mcchappy.svn.cli.SvnCliBackendTestMain', config['svn'], config['workingCopy']], check=True)
    after = snapshot()
    for label, old, new in zip(('revision', 'tree', 'content', 'property', 'status'), before, after):
        if old != new:
            raise AssertionError(f'Read operations changed {label}: before={old!r}, after={new!r}')
    added = fixture.create_added(pathlib.Path(temp) / 'added-fixture')
    subprocess.run(['java', '-cp', os.pathsep.join((str(backend_classes), str(classes))),
                    'jp.updateit.editroom.mcchappy.svn.cli.SvnCliBackendTestMain', added['svn'], added['workingCopy'], 'added'], check=True)
    if subprocess.check_output(['svnlook', 'cat', added['repository'], '追加 a@b.txt']) != b'added\n':
        raise AssertionError('The added file was not committed')
    branches = fixture.create_branches(pathlib.Path(temp) / 'branches-fixture')
    def branch_snapshot():
        import xml.etree.ElementTree as ET
        return (
            subprocess.check_output(['svnlook', 'youngest', branches['repository']]),
            subprocess.check_output(['svnlook', 'tree', '--full-paths', branches['repository']]),
            pathlib.Path(branches['workingCopy'], '日本語 a@b.txt').read_bytes(),
            ET.canonicalize(subprocess.check_output([branches['svn'], 'status', '--xml', branches['workingCopy']]).decode('utf-8'), strip_text=True),
            subprocess.check_output([branches['svn'], 'info', '--show-item', 'url', branches['workingCopy']]),
        )
    branch_before = branch_snapshot()
    subprocess.run(['java', '-cp', os.pathsep.join((str(backend_classes), str(classes))),
                    'jp.updateit.editroom.mcchappy.svn.cli.SvnRepositoryReadTestMain', branches['svn'], branches['workingCopy'], branches['repository']], check=True)
    if branch_snapshot() != branch_before:
        raise AssertionError('Repository URL reads changed or switched the V2 working copy/repository')
    # A separate working copy keeps the original fixture, history and read-only invariants intact.
    catroot = pathlib.Path(temp) / 'encoding'
    seed = catroot / 'seed'
    seed.mkdir(parents=True)
    sample = 'header\r\n日本ABC\nend'
    for name, data in {'le.txt': b'\xff\xfe' + sample.encode('utf-16-le'),
                       'be.txt': b'\xfe\xff' + sample.encode('utf-16-be'),
                       'utf8.txt': sample.encode(), 'broken.bin': b'\xff\xfeA', 'true.bin': b'\x00\x01\xff'}.items():
        (seed / name).write_bytes(data)
    repo = catroot / 'repo'
    subprocess.run(['svnadmin','create',str(repo)],check=True)
    subprocess.run([config['svn'],'import','-q',str(seed),repo.as_uri(),'-m','encoding fixtures'],check=True)
    wc = catroot / 'wc'
    subprocess.run([config['svn'],'checkout','-q',repo.as_uri(),str(wc)],check=True)
    subprocess.run(['java','-cp',os.pathsep.join((str(backend_classes),str(classes))),
                    'jp.updateit.editroom.mcchappy.svn.cli.SvnCliBackendTestMain',config['svn'],str(wc),'cat-encodings'],check=True)
    annotated = fixture.create_blame(pathlib.Path(temp) / 'blame-fixture')
    with fixture.serve(pathlib.Path(temp) / 'served-fixture') as served:
        subprocess.run(['java', '-cp', os.pathsep.join((str(backend_classes), str(classes))),
                        'jp.updateit.editroom.mcchappy.svn.cli.SvnBlameAlignmentTestMain', annotated['svn'], annotated['committing'],
                        annotated['updating'], annotated['workingCopy'], annotated['url'], served['url'], served['workingCopy']], check=True)
print('NATIVE TRANSPORT VERIFIED; packaged runtimes, Subclipse and Eclipse UI require separate acceptance.')
