package jp.updateit.editroom.mcchappy.core;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Encoding-preserving edit_file regression test (MS932, EUC-JP, BOM, CRLF, scope). */
public final class WorkspaceEditToolsTestMain {
    private static final Charset MS932 = Charset.forName("windows-31j");
    private static final Charset EUC_JP = Charset.forName("EUC-JP");

    public static void main(String[] args) throws Exception {
        Path workspace = Files.createTempDirectory("codex-edit-tools");
        Path project = Files.createDirectories(workspace.resolve("project"));
        Path readOnly = Files.createDirectories(workspace.resolve("readonly"));
        ProjectScope scope = new ProjectScope(workspace,
                List.of(new ProjectScope.ProjectRoot("project", project)), true, true,
                List.of(new ProjectScope.ProjectRoot("project", project),
                        new ProjectScope.ProjectRoot("readonly", readOnly)));

        // MS932 with CRLF: Japanese replacement is written back as MS932 and CRLF.
        Path sjis = project.resolve("Messages.java");
        Files.write(sjis, "class A {\r\n  String s = \"日本語\";\r\n}\r\n".getBytes(MS932));
        Map<String, Object> result = edit(scope, "project/Messages.java",
                edit("String s = \"日本語\";\n", "String s = \"日本語\";\n  String t = \"追加\";\n"), null);
        require(success(result), "MS932 edit must succeed: " + text(result));
        require(text(result).contains("MS932") && text(result).contains("CRLF"), "result must report encoding");
        require(Arrays.equals(Files.readAllBytes(sjis),
                "class A {\r\n  String s = \"日本語\";\r\n  String t = \"追加\";\r\n}\r\n".getBytes(MS932)),
                "MS932 bytes and CRLF line endings must be preserved");

        // read_file reports the same encoding edit_file writes.
        require(text(WorkspaceReadTools.execute(scope, "read_file", Map.of("path", "project/Messages.java")))
                .contains("encoding: MS932"), "read_file must label MS932");

        // Characters MS932 cannot represent are refused and the file is untouched.
        byte[] before = Files.readAllBytes(sjis);
        result = edit(scope, "project/Messages.java", edit("追加", "😀"), null);
        require(!success(result) && Arrays.equals(before, Files.readAllBytes(sjis)),
                "unmappable text must be refused without changing the file");

        // Ambiguous and missing oldText are refused atomically.
        Path ambiguous = project.resolve("dup.txt");
        Files.writeString(ambiguous, "x\nx\n", StandardCharsets.UTF_8);
        require(!success(edit(scope, "project/dup.txt", edit("x", "y"), null)), "ambiguous edit must fail");
        require(success(edit(scope, "project/dup.txt", Map.of("oldText", "x", "newText", "y", "replaceAll", true),
                null)) && Files.readString(ambiguous).equals("y\ny\n"), "replaceAll must replace each occurrence");
        Map<String, Object> twoEdits = Map.of("path", "project/dup.txt",
                "edits", List.of(edit("y\ny", "z\ny"), edit("missing", "w")));
        require(!success(WorkspaceEditTools.execute(scope, WorkspaceEditTools.EDIT_FILE, twoEdits, null))
                && Files.readString(ambiguous).equals("y\ny\n"), "a failing later edit must leave the file unchanged");

        // UTF-8 with BOM keeps the BOM.
        Path bom = project.resolve("bom.txt");
        Files.write(bom, concat(new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF }, "あいう\n".getBytes(StandardCharsets.UTF_8)));
        require(success(edit(scope, "project/bom.txt", edit("いう", "えお"), null)), "BOM edit must succeed");
        require(Arrays.equals(Files.readAllBytes(bom), concat(new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF },
                "あえお\n".getBytes(StandardCharsets.UTF_8))), "UTF-8 BOM must be preserved");

        // EUC-JP is used when Eclipse says so (MS932 could otherwise decode these bytes as kana).
        Path euc = project.resolve("euc.properties");
        Files.write(euc, "key=日本\n".getBytes(EUC_JP));
        require(success(edit(scope, "project/euc.properties", edit("日本", "日本語"), path -> EUC_JP)),
                "EUC-JP edit must succeed");
        require(Arrays.equals(Files.readAllBytes(euc), "key=日本語\n".getBytes(EUC_JP)), "EUC-JP must be preserved");

        // An ASCII-only file follows the Eclipse encoding for new Japanese text.
        Path ascii = project.resolve("Ascii.java");
        Files.writeString(ascii, "// TODO\n", StandardCharsets.US_ASCII);
        require(success(edit(scope, "project/Ascii.java", edit("TODO", "未実装"), path -> MS932)),
                "ASCII edit must succeed");
        require(Arrays.equals(Files.readAllBytes(ascii), "// 未実装\n".getBytes(MS932)),
                "ASCII files must take the Eclipse encoding for new text");

        // Readable but not writable projects, and paths outside the workspace, are refused.
        Path locked = readOnly.resolve("Locked.java");
        Files.writeString(locked, "a\n");
        require(!success(edit(scope, "readonly/Locked.java", edit("a", "b"), null))
                && Files.readString(locked).equals("a\n"), "non-selected projects must not be writable");
        require(!success(edit(scope, "../outside.txt", edit("a", "b"), null)), "outside paths must be refused");

        checkDefaultHints(scope, project);
        checkEncodingAmbiguity(scope, project);
        checkOutsideChanges(scope, project);
        checkRemovedAlias(scope, project);
        checkConcurrentEdits(scope, project);
        checkFileMetadata(scope, project);
        checkResultSize(scope, project);
        System.out.println("WORKSPACE EDIT TOOLS TEST PASSED");
    }

    private static void checkDefaultHints(ProjectScope scope, Path project) throws Exception {
        // A content-type/workspace default is not an explicit project/file setting.
        for (var pair : List.of(List.of(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1),
                List.of(MS932, StandardCharsets.UTF_8), List.of(StandardCharsets.UTF_8, MS932))) {
            Charset actual = pair.get(0), hint = pair.get(1);
            Path file = project.resolve("implicit.txt");
            Files.write(file, "日本語=A".getBytes(actual));
            var read = WorkspaceReadTools.execute(scope, "read_file", Map.of("path", "project/implicit.txt"),
                    p -> hint, (p, bytes) -> null);
            require(success(read) && text(read).contains("日本語=A"), "wrong text with implicit " + hint);
            var edited = WorkspaceEditTools.execute(scope, "edit_file", Map.of("path", "project/implicit.txt",
                    "edits", List.of(edit("A", "追加"))), p -> hint, (p, bytes) -> null);
            require(success(edited) && Arrays.equals(Files.readAllBytes(file), "日本語=追加".getBytes(actual)),
                    "implicit " + hint + " must not convert a " + actual + " file");
        }
    }

    private static void checkEncodingAmbiguity(ProjectScope scope, Path project) throws Exception {
        String path = "project/names.txt";
        Path file = project.resolve("names.txt");
        var hex = java.util.HexFormat.of();
        byte[] original = "label=名\nx=TODO\n".getBytes(EUC_JP);
        require(hex.formatHex(original).equals("6c6162656c3dccbe0a783d544f444f0a"), "exact two-line EUC-JP fixture");
        Files.write(file, original);
        var read = WorkspaceReadTools.execute(scope, "read_file", Map.of("path", path), null, (p, bytes) -> EUC_JP);
        require(success(read) && text(read).contains("label=名") && text(read).contains("encoding: EUC-JP"),
                "EUC-JP 名 is also a valid but different UTF-8 character: " + text(read));
        require(success(explicitEdit(scope, path, edit("TODO", "日本語"), p -> EUC_JP))
                && hex.formatHex(Files.readAllBytes(file)).equals("6c6162656c3dccbe0a783dc6fccbdcb8ec0a"),
                "explicit EUC-JP must win for reads and edits");

        original = hex.parseHex("ed403d410a");
        Files.write(file, original);
        require(success(explicitEdit(scope, path, edit("A", "A"), p -> MS932))
                && Arrays.equals(Files.readAllBytes(file), original), "no-op must preserve ED40, not rewrite FA5C");
        require(success(explicitEdit(scope, path, edit("纊=A", "纊=B"), p -> MS932))
                && Arrays.equals(Files.readAllBytes(file), hex.parseHex("ed403d420a")),
                "an unchanged noncanonical prefix inside the matched text must be preserved");
        original = hex.parseHex("41ed4041");
        Files.write(file, original);
        var ambiguous = explicitEdit(scope, path, Map.of("oldText", "A", "newText", "B", "replaceAll", true), p -> MS932);
        require(!success(ambiguous) && Arrays.equals(Files.readAllBytes(file), original),
                "refuse rather than normalize an unedited alias between separate replacements");

        original = hex.parseHex("93fa0a"); // valid Windows-31J, invalid UTF-8
        Files.write(file, original);
        require(!success(explicitEdit(scope, path, edit("日", "月"), p -> StandardCharsets.UTF_8))
                && Arrays.equals(original, Files.readAllBytes(file)), "never guess past malformed configured UTF-8");
        require(!success(WorkspaceReadTools.execute(scope, "read_file", Map.of("path", path),
                null, (p, bytes) -> StandardCharsets.UTF_8)), "don't report a successful read in a different charset");
        original = hex.parseHex("efbbbf544f444f");
        Files.write(file, original);
        require(!success(explicitEdit(scope, path, edit("TODO", "済"), p -> EUC_JP))
                && Arrays.equals(original, Files.readAllBytes(file)), "a conflicting BOM must not override the charset");
    }

    /** The charset callback runs after the file was read, which makes an outside change deterministic. */
    private static void checkOutsideChanges(ProjectScope scope, Path project) throws Exception {
        Path file = Files.writeString(project.resolve("outside.txt"), "a\nb\n");
        Map<String, Object> result = edit(scope, "project/outside.txt", edit("a\n", "A\n"), path -> {
            write(path, "a\nB from an editor\n");
            return null;
        });
        require(!success(result) && text(result).contains("read_file"), "an outside change must be reported: " + text(result));
        require(Files.readString(file).equals("a\nB from an editor\n"), "an outside change must not be overwritten");
        require(success(edit(scope, "project/outside.txt", edit("a\n", "A\n"), null))
                && Files.readString(file).equals("A\nB from an editor\n"), "the edit must work after reading again");

        result = edit(scope, "project/outside.txt", edit("A\n", "C\n"), path -> {
            try { Files.delete(path); } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            return null;
        });
        require(!success(result) && !Files.exists(file), "saving must not bring a deleted file back: " + text(result));
        try (var files = Files.list(project)) {
            require(files.noneMatch(path -> path.toString().endsWith(".codex-edit")), "temporary files must be removed");
        }
    }

    /** If Eclipse no longer names the file by this alias, do not save to its former target. */
    private static void checkRemovedAlias(ProjectScope scope, Path project) throws Exception {
        Path target = Files.writeString(project.resolve("alias-target.txt"), "original\n");
        Path alias = project.resolve("removed-alias.txt");
        try {
            Files.createSymbolicLink(alias, target);
        } catch (UnsupportedOperationException | java.io.IOException noLinks) {
            return;
        }
        Map<String, Object> result = edit(scope, "project/removed-alias.txt", edit("original", "modified"), path -> {
            try { Files.delete(path); } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            return null;
        });
        require(!success(result) && text(result).contains("read_file"),
                "a removed alias must be reported instead of editing its former target: " + text(result));
        require(!Files.exists(alias) && Files.readString(target).equals("original\n"),
                "the former target must stay unchanged and the removed alias must stay removed");
    }

    /** Successful edits of one file must all survive, also through a symbolic link. */
    private static void checkConcurrentEdits(ProjectScope scope, Path project) throws Exception {
        int editors = 8;
        StringBuilder start = new StringBuilder(), expected = new StringBuilder();
        for (int i = 0; i < editors; i++) {
            start.append("line").append(i).append(";\n");
            expected.append("done").append(i).append(";\n");
        }
        Path file = project.resolve("shared.txt");
        String alias = "project/shared.txt";
        try {
            Files.createSymbolicLink(project.resolve("link.txt"), file);
            alias = "project/link.txt";
        } catch (UnsupportedOperationException | java.io.IOException noLinks) {
            // Windows without the symbolic link privilege: check the plain path only.
        }
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(editors)) {
            for (int round = 0; round < 50; round++) {
                Files.writeString(file, start);
                var ready = new java.util.concurrent.CyclicBarrier(editors);
                var pending = new java.util.ArrayList<java.util.concurrent.Future<Map<String, Object>>>();
                for (int i = 0; i < editors; i++) {
                    int line = i;
                    String path = i % 2 == 0 ? "project/shared.txt" : alias;
                    pending.add(pool.submit(() -> {
                        ready.await();
                        return edit(scope, path, edit("line" + line + ";", "done" + line + ";"), null);
                    }));
                }
                for (var result : pending) require(success(result.get()), "concurrent edit failed: " + text(result.get()));
                require(Files.readString(file).equals(expected.toString()),
                        "round " + round + " lost a successful edit: " + Files.readString(file));
            }
            require(alias.endsWith("shared.txt") || Files.isSymbolicLink(project.resolve("link.txt")),
                    "editing through a link must keep the link");

            // A slow edit must not hold up another file: the first waits for the second to finish.
            Files.writeString(project.resolve("slow.txt"), "a\n");
            Files.writeString(project.resolve("other.txt"), "a\n");
            var otherDone = new java.util.concurrent.CountDownLatch(1);
            var slow = pool.submit(() -> edit(scope, "project/slow.txt", edit("a", "b"), path -> {
                try {
                    require(otherDone.await(10, java.util.concurrent.TimeUnit.SECONDS), "different files must not wait for each other");
                } catch (InterruptedException error) { throw new IllegalStateException(error); }
                return null;
            }));
            require(success(edit(scope, "project/other.txt", edit("a", "b"), null)), "edit of another file");
            otherDone.countDown();
            require(success(slow.get()), "slow edit: " + text(slow.get()));
        }
        var locks = WorkspaceEditTools.class.getDeclaredField("LOCKS");
        locks.setAccessible(true);
        require(((Map<?, ?>) locks.get(null)).isEmpty(), "file locks must be released");
    }

    /** Native tool entry point must not silently sever a hard link or discard a user attribute. */
    private static void checkFileMetadata(ProjectScope scope, Path project) throws Exception {
        Path file = Files.writeString(project.resolve("metadata.txt"), "old");
        var store = Files.getFileStore(file);
        if (store.supportsFileAttributeView("unix")) {
            Path peer = Files.createLink(project.resolve("peer.txt"), file);
            var refused = edit(scope, "project/metadata.txt", edit("old", "new"), null);
            require(!success(refused) && text(refused).contains("hard links"),
                    "detected hard links must be refused: " + refused);
            require(Files.isSameFile(file, peer) && Files.readString(peer).equals("old")
                    && Files.readString(file).equals("old"), "neither hard-linked name may change");
            Files.delete(peer);
            var linkedDuringEdit = edit(scope, "project/metadata.txt", edit("old", "new"), path -> {
                try { Files.createLink(peer, path); }
                catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                return null;
            });
            require(!success(linkedDuringEdit) && Files.isSameFile(file, peer)
                    && Files.readString(peer).equals("old"), "new hard link during editing must not be detached");
            Files.delete(peer);
            System.out.println("HARD LINK PRESERVATION TEST PASSED");
        } else {
            System.out.println("HARD LINK PRESERVATION TEST SKIPPED: link count not exposed by provider");
        }
        boolean supportsAttributes = store.supportsFileAttributeView(java.nio.file.attribute.UserDefinedFileAttributeView.class);
        var fileView = Files.getFileAttributeView(file, java.nio.file.attribute.UserDefinedFileAttributeView.class);
        if (supportsAttributes) {
            fileView.write("reviewfixture", java.nio.ByteBuffer.wrap(new byte[] {0, 1, (byte) 0xfe}));
            fileView.write("empty", java.nio.ByteBuffer.allocate(0));
        }
        require(WorkspaceEditTools.editableAttributes(List.of("com.apple.provenance", "com.apple.quarantine",
                "com.apple.macl", "reviewfixture")).equals(List.of("com.apple.quarantine", "reviewfixture")),
                "only attributes managed by macOS may be excluded");
        boolean supportsPosix = store.supportsFileAttributeView(java.nio.file.attribute.PosixFileAttributeView.class);
        var mode = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
        if (supportsPosix) Files.setPosixFilePermissions(file, mode);
        var result = edit(scope, "project/metadata.txt", edit("old", "new"), null);
        require(success(result) && Files.readString(file).equals("new"), "normal file edit: " + result);
        if (supportsAttributes) {
            var updated = Files.getFileAttributeView(file, java.nio.file.attribute.UserDefinedFileAttributeView.class);
            java.nio.ByteBuffer data = java.nio.ByteBuffer.allocate(3);
            require(updated.read("reviewfixture", data) == 3
                    && Arrays.equals(data.array(), new byte[] {0, 1, (byte) 0xfe})
                    && updated.list().contains("empty") && updated.size("empty") == 0,
                    "binary and empty user attributes must survive atomic replacement");
            System.out.println("USER-DEFINED FILE ATTRIBUTE TEST PASSED");
        } else {
            System.out.println("USER-DEFINED FILE ATTRIBUTE TEST SKIPPED: unsupported by provider");
        }
        if (supportsPosix) require(Files.getPosixFilePermissions(file).equals(mode), "executable bits must survive");
        try (var files = Files.list(project)) {
            require(files.noneMatch(path -> path.toString().endsWith(".codex-edit")), "edit temp files must be removed");
        }
    }

    /** A result over the 4 MiB input limit is refused, so every saved file can be edited again. */
    private static void checkResultSize(ProjectScope scope, Path project) throws Exception {
        int limit = 4 * 1024 * 1024;
        Path file = project.resolve("size.txt");
        String path = "project/size.txt";

        // Exactly at the limit is saved and stays editable; one more byte is refused.
        Files.writeString(file, "x".repeat(limit - 2) + "AB");
        require(success(edit(scope, path, edit("AB", "CD"), null)), "a result of exactly 4 MiB must be saved");
        require(success(edit(scope, path, edit("CD", "EF"), null)), "a saved 4 MiB file must be editable again");
        refuseSize(scope, file, path, null, edit("EF", "EFG"));

        // Many replacements, each small: 0.75 MiB would become 4.5 MiB.
        Files.writeString(file, "TOKEN------\n".repeat(65_536));
        refuseSize(scope, file, path, null, all("TOKEN", "T".repeat(65)));
        require(success(edit(scope, path, all("TOKEN", "T".repeat(8)), null))
                && Files.size(file) == 65_536L * 15, "a large replaceAll within the limit must still work");

        // The estimate must not overflow int: 65,536 x 200,000 characters.
        Files.writeString(file, "TOKEN------\n".repeat(65_536));
        refuseSize(scope, file, path, null, all("TOKEN", "T".repeat(200_000)));

        // An intermediate text over the limit is refused even if a later edit would shrink it.
        refuseSize(scope, file, path, null, List.of(all("TOKEN", "T".repeat(65)), all("T".repeat(65), "t")));

        // The characters fit but their bytes do not: 3 bytes each in UTF-8, 2 in MS932 and EUC-JP.
        for (Charset charset : List.of(StandardCharsets.UTF_8, MS932, EUC_JP)) {
            int chars = limit / "日".getBytes(charset).length + 1;
            Files.write(file, ("日本語\n" + "a".repeat(chars)).getBytes(charset));
            refuseSize(scope, file, path, charset, all("a", "日"));
            require(success(explicitEdit(scope, path, edit("日本語", "本日"), p -> charset))
                    && Arrays.equals(Files.readAllBytes(file), ("本日\n" + "a".repeat(chars)).getBytes(charset)),
                    charset + " must stay editable after a refused edit");

            // The same holds between edits, even if a later edit shrinks the text again.
            Files.write(file, "a".repeat(chars).getBytes(charset));
            refuseSize(scope, file, path, charset, List.of(all("a", "日"), all("日", "b")));
            // An intermediate text of at most 4 MiB is fine, also with characters the encoding lacks.
            Files.write(file, "a".repeat(1_000).getBytes(charset));
            require(success(WorkspaceEditTools.execute(scope, WorkspaceEditTools.EDIT_FILE, Map.of("path", path,
                    "edits", List.of(all("a", "日😀"), all("日😀", "b"))), null, (p, bytes) -> charset))
                    && Arrays.equals(Files.readAllBytes(file), "b".repeat(1_000).getBytes(charset)),
                    charset + " must allow a small intermediate text");
        }

        // The BOM counts towards the limit.
        byte[] mark = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
        Files.write(file, concat(mark, ("x".repeat(limit - 4) + "A").getBytes(StandardCharsets.UTF_8)));
        require(success(edit(scope, path, edit("A", "B"), null)), "4 MiB including the BOM must be saved");
        refuseSize(scope, file, path, null, edit("B", "BC"));
    }

    private static void refuseSize(ProjectScope scope, Path file, String path, Charset charset,
            Map<String, Object> edit) throws Exception {
        refuseSize(scope, file, path, charset, List.of(edit));
    }

    private static void refuseSize(ProjectScope scope, Path file, String path, Charset charset,
            List<Map<String, Object>> edits) throws Exception {
        byte[] before = Files.readAllBytes(file);
        // A replaced file would get a new key (inode) and lose this old time.
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L));
        var attributes = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        var result = WorkspaceEditTools.execute(scope, WorkspaceEditTools.EDIT_FILE,
                Map.of("path", path, "edits", edits), null, (p, bytes) -> charset);
        require(!success(result) && text(result).contains("exceed 4 MiB")
                && text(result).contains("The file was not changed"), "an oversized result must be refused: " + text(result));
        var after = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        require(Arrays.equals(before, Files.readAllBytes(file))
                && attributes.lastModifiedTime().equals(after.lastModifiedTime())
                && java.util.Objects.equals(attributes.fileKey(), after.fileKey()),
                "an oversized result must leave the file untouched");
    }

    private static Map<String, Object> all(String oldText, String newText) {
        return Map.of("oldText", oldText, "newText", newText, "replaceAll", true);
    }

    private static void write(Path path, String value) {
        try { Files.writeString(path, value); } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }

    private static Map<String, Object> edit(String oldText, String newText) {
        return Map.of("oldText", oldText, "newText", newText);
    }

    private static Map<String, Object> edit(ProjectScope scope, String path, Map<String, Object> edit,
            java.util.function.Function<Path, Charset> charset) {
        return WorkspaceEditTools.execute(scope, WorkspaceEditTools.EDIT_FILE,
                Map.of("path", path, "edits", List.of(edit)), charset);
    }

    private static Map<String, Object> explicitEdit(ProjectScope scope, String path, Map<String, Object> edit,
            java.util.function.Function<Path, Charset> charset) {
        return WorkspaceEditTools.execute(scope, WorkspaceEditTools.EDIT_FILE,
                Map.of("path", path, "edits", List.of(edit)), null, (p, bytes) -> charset.apply(p));
    }

    private static boolean success(Map<String, Object> result) {
        return Boolean.TRUE.equals(result.get("success"));
    }

    private static String text(Map<String, Object> result) {
        Object items = result.get("contentItems");
        return items instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> item
                ? String.valueOf(item.get("text")) : "";
    }

    private static byte[] concat(byte[] left, byte[] right) {
        byte[] value = Arrays.copyOf(left, left.length + right.length);
        System.arraycopy(right, 0, value, left.length, right.length);
        return value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
