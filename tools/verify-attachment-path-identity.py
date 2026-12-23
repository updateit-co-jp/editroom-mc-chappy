#!/usr/bin/env python3
"""Exercise both production D&D resolvers without an SWT workbench."""

import runpy
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseContextResolver.java'
EXTRACT = runpy.run_path(str(ROOT / 'tools/verify-new-thread-send.py'))['extract']
SIGNATURES = (
    '    record Attachment(',
    '    List<Attachment> attachmentsFromWorkbenchSelection(',
    '    List<Attachment> attachmentsFromPaths(',
    '    private Attachment fileAttachment(',
    '    private Attachment pathAttachment(',
    '    private static Attachment attachmentFromBytes(',
    '    private static LimitedBytes readLimited(',
    '    private static Charset charset(',
    '    private static boolean isBinary(',
    '    private static boolean allows(',
    '    private static IFile file(',
    '    private static String shortPath(',
    '    private static String language(',
    '    private static String safeMessage(',
    '    private record LimitedBytes(',
)
HARNESS = """
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiConsumer;

public final class EclipseContextResolver {
    // Minimal Eclipse selection/resource adapters; contents are actual files.
    interface IResource {}
    interface IAdaptable { <T> T getAdapter(Class<T> type); }
    interface IStructuredSelection { List<?> toList(); }
    static final class CoreException extends Exception {
        private static final long serialVersionUID = 1L;
    }
    record EclipsePath(Path path) {
        File toFile() { return path.toFile(); }
        String toPortableString() { return path.toString(); }
    }
    record IFile(Path path) implements IResource {
        EclipsePath getLocation() { return new EclipsePath(path); }
        EclipsePath getFullPath() { return new EclipsePath(path); }
        boolean exists() { return Files.isRegularFile(path); }
        String getCharset(boolean inherited) { return "UTF-8"; }
        InputStream getContents(boolean force) throws CoreException, IOException {
            return Files.newInputStream(path);
        }
    }
    record ProjectScope(Path root) {
        boolean allowsRead(Path path) { return path.toAbsolutePath().normalize().startsWith(root); }
    }

    static final class SWT { static final int NONE=0; }
    static final class Table {
        final List<TableItem> items = new ArrayList<>();
        TableItem getItem(int index) { return items.get(index); }
    }
    static final class TableItem {
        String text;
        TableItem(Table table, int style) { table.items.add(this); }
        void setText(String value) { text=value; }
        void setData(Object value) { }
    }
    static final class MessageDialog {
        static int calls;
        static void openWarning(Object shell, String title, String message) { calls++; }
    }
    record Site(Object getShell) { }
    Site getSite() { return new Site(null); }
    ProjectScope currentProjectScope() { return scope; }
    ProjectScope scope;
    final List<Attachment> attachments = new ArrayList<>();
    final Table attachmentsTable = new Table();
    String status;
    void setStatus(String value) { status=value; }
    void resizeAuxiliaryTable(Table table) { }
    // __PRODUCTION__

    private static void assertAttachments(String route, List<Attachment> actual, Path a, Path b) {
        if (!actual.stream().map(Attachment::sourcePath).toList().equals(List.of(a, b))) {
            throw new AssertionError(route + ": expected two distinct paths in drop order, found " + actual.size());
        }
        if (!actual.get(0).label().equals(actual.get(1).label())) {
            throw new AssertionError("fixture must produce the same short label");
        }
        if (!actual.get(0).content().contains("first file")
                || !actual.get(1).content().contains("second file")) {
            throw new AssertionError(route + ": attachment contents differ from the selected files");
        }
    }

    public static void main(String[] args) throws IOException {
        Path root = Path.of(args[0]).toAbsolutePath();
        Path allowed = root.resolve("project");
        Path a = allowed.resolve("module-a/src/readme.txt");
        Path b = allowed.resolve("module-b/src/readme.txt");
        Path repeated = b.getParent().resolve(".").resolve("readme.txt");
        Path outside = root.resolve("other/src/readme.txt");
        for (Path path : List.of(a, b, outside)) Files.createDirectories(path.getParent());
        Files.writeString(a, "first file");
        Files.writeString(b, "second file");
        Files.writeString(outside, "excluded file");
        var resolver = new EclipseContextResolver();
        var scope = new ProjectScope(allowed);
        assertAttachments("native drop", resolver.attachmentsFromPaths(
                new String[] {a.toString(), b.toString(), repeated.toString(), outside.toString()},
                scope), a, b);
        assertAttachments("workbench drop", resolver.attachmentsFromWorkbenchSelection(
                (IStructuredSelection) () -> List.of(new IFile(a), new IFile(b),
                        new IFile(repeated), new IFile(outside)), scope), a, b);
        var paths = new ArrayList<String>();
        for (int i=0; i<20; i++) {
            Path file = allowed.resolve("project" + i + "/src/readme.txt");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "same content");
            paths.add(file.toString());
        }
        resolver.scope = scope;
        var items = resolver.attachmentsFromPaths(paths.toArray(String[]::new), scope);
        resolver.addDroppedAttachments(items);
        if (resolver.attachments.size()!=8 || MessageDialog.calls!=1
                || !"Attached 8 file(s); skipped 12".equals(resolver.status)
                || resolver.attachmentsTable.items.stream().map(item -> item.text).distinct().count()!=8)
            throw new AssertionError("batch status, warning count or colliding labels");
        resolver.addDroppedAttachments(items.subList(0, 2));
        if (!"Attached 0 file(s); skipped 2".equals(resolver.status) || MessageDialog.calls!=1)
            throw new AssertionError("already-attached files must not count as additions");

        var size = new EclipseContextResolver();
        size.scope = scope;
        for (int i=0; i<4; i++) size.addAttachment(new Attachment("f"+i, "x".repeat(200_000)));
        size.addDroppedAttachments(items.subList(0, 2));
        if (size.attachments.size()!=4 || MessageDialog.calls!=2
                || !"Attached 0 file(s); skipped 2".equals(size.status))
            throw new AssertionError("combined size limit must warn once");
        size.addAttachment(items.get(0));
        if (MessageDialog.calls!=3) throw new AssertionError("single attachment should still warn");
        System.out.println("Attachment identity, drop status, warnings and size limits passed");
    }
}
"""


def main():
    source = SOURCE.read_text(encoding='utf-8')
    constants = '\n'.join(line for line in source.splitlines()
                          if line.startswith('    private static final int MAX_FILE_BYTES =')
                          or line.startswith('    private static final int MAX_ATTACHMENT_'))
    production = constants + '\n' + '\n'.join(EXTRACT(source, sig) for sig in SIGNATURES)
    view = SOURCE.with_name('CodexView.java').read_text(encoding='utf-8')
    production += '\n' + '\n'.join(line for line in view.splitlines()
                                   if line.startswith('    private static final int MAX_ATTACHMENT'))
    production += '\n' + '\n'.join(EXTRACT(view, sig) for sig in (
        '    private void addAttachment(', '    private void addDroppedAttachments(',
        '    private boolean tryAddAttachment('))
    with tempfile.TemporaryDirectory(prefix='codex-attachment-path-') as temp:
        root = Path(temp)
        java = root / 'EclipseContextResolver.java'
        java.write_text(HARNESS.replace('    // __PRODUCTION__', production), encoding='utf-8')
        subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all',
                        '-Werror', '-d', temp, str(java)], check=True)
        subprocess.run(['java', '-cp', temp, 'EclipseContextResolver', temp], check=True)


if __name__ == '__main__':
    main()
