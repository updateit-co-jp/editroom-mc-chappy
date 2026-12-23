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

        System.out.println("WORKSPACE EDIT TOOLS TEST PASSED");
    }

    private static Map<String, Object> edit(String oldText, String newText) {
        return Map.of("oldText", oldText, "newText", newText);
    }

    private static Map<String, Object> edit(ProjectScope scope, String path, Map<String, Object> edit,
            java.util.function.Function<Path, Charset> charset) {
        return WorkspaceEditTools.execute(scope, WorkspaceEditTools.EDIT_FILE,
                Map.of("path", path, "edits", List.of(edit)), charset);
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
