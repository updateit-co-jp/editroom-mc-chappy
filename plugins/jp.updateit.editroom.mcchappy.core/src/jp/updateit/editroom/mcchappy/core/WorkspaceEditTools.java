package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Encoding-preserving text replacement for files in the selected Working projects.
 *
 * <p>Codex's own apply_patch assumes UTF-8 and fails on MS932/EUC-JP sources, which
 * made the model fall back to shell conversions or GUI applications, each with an
 * approval dialog. This tool decodes the file in its own encoding, applies literal
 * replacements and writes it back in the same encoding with the same BOM and line
 * endings, in one call and without a shell. It never converts a file to a different
 * encoding and refuses text the original encoding cannot represent.
 *
 * <p>Several threads can edit the same file. Edits of one file run one after another, and a
 * file changed by anyone else (an editor, a shell command) after it was read is not overwritten.
 */
public final class WorkspaceEditTools {
    public static final String NAMESPACE = "eclipse_edit";
    public static final String EDIT_FILE = "edit_file";
    private static final long MAX_FILE_BYTES = 4L * 1024L * 1024L;
    private static final int MAX_EDITS = 50;
    private static final int MAX_TEXT = 200_000;
    private static final Charset MS932 = Charset.forName("windows-31j");
    private static final Charset EUC_JP = Charset.forName("EUC-JP");

    /** One entry per file being edited now; removed when its last edit ends. */
    private static final ConcurrentHashMap<Path, FileLock> LOCKS = new ConcurrentHashMap<>();

    private WorkspaceEditTools() { }

    public static List<Map<String, Object>> definitions() {
        Map<String, Object> edit = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("oldText", "newText"),
                "properties", Map.of(
                        "oldText", Map.of("type", "string", "description",
                                "Exact existing text to replace, including indentation. Use \\n for line "
                                        + "breaks; the file's own line endings (CRLF or LF) are matched."),
                        "newText", Map.of("type", "string", "description",
                                "Replacement text. Use \\n for line breaks; written with the file's line endings."),
                        "replaceAll", Map.of("type", "boolean", "description",
                                "Replace every occurrence. Default false: oldText must occur exactly once.")));
        return List.of(Map.of(
                "type", "namespace", "name", NAMESPACE,
                "description", "Built-in Eclipse file editing that preserves each file's character encoding "
                        + "(UTF-8, UTF-8 with BOM, MS932/Shift_JIS, EUC-JP), BOM and line endings. "
                        + "Only files inside the selected Working projects can be edited. No shell, no approval.",
                "tools", List.of(Map.of("type", "function", "name", EDIT_FILE, "deferLoading", false,
                        "description", "Edit an existing text file by exact literal replacements, applied in order "
                                + "and written atomically in the file's original encoding. Use this instead of "
                                + "apply_patch, PowerShell or encoding conversions for any file that is not plain "
                                + "UTF-8 (for example Shift_JIS/MS932 .java or .properties files); it also works "
                                + "for UTF-8 files. Read the file with read_file first to copy oldText exactly.",
                        "inputSchema", Map.of("type", "object", "additionalProperties", false,
                                "required", List.of("path", "edits"),
                                "properties", Map.of(
                                        "path", Map.of("type", "string", "description",
                                                "Workspace-relative, project-relative or absolute path"),
                                        "edits", Map.of("type", "array", "minItems", 1, "maxItems", MAX_EDITS,
                                                "items", edit)))))));
    }

    public static boolean handles(ServerRequest request) {
        return request != null && "item/tool/call".equals(request.method())
                && NAMESPACE.equals(JsonValues.string(JsonValues.object(request.params()).get("namespace")));
    }

    /**
     * @param eclipseCharset the encoding Eclipse uses for a path (file, folder,
     *        project or workspace setting), or null when unknown
     */
    public static Map<String, Object> execute(ProjectScope scope, String tool, Map<String, Object> arguments,
            Function<Path, Charset> eclipseCharset) {
        if (scope == null || scope.workspaceRoot() == null) {
            return failure("Eclipse workspace root is not available");
        }
        if (!EDIT_FILE.equals(tool)) {
            return failure("Unknown Eclipse edit tool: " + tool);
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        try {
            Path path = WorkspaceReadTools.resolvePath(scope, JsonValues.string(args.get("path")));
            if (!scope.allowsWrite(path)) {
                return failure("Path is outside the selected Working projects; it cannot be edited: " + path);
            }
            if (!Files.isRegularFile(path)) {
                return failure("File does not exist (edit_file only edits existing files): " + path);
            }
            List<Object> edits = JsonValues.array(args.get("edits"));
            if (edits.isEmpty() || edits.size() > MAX_EDITS) {
                return failure("Provide 1 to " + MAX_EDITS + " edits");
            }
            // Aliases of one file, such as symbolic links, must share its lock and its content.
            Path file = path.toRealPath();
            if (!scope.allowsWrite(file)) {
                return failure("Path is outside the selected Working projects; it cannot be edited: " + path);
            }
            FileLock lock = LOCKS.compute(file, (key, current) -> {
                FileLock entry = current == null ? new FileLock() : current;
                entry.users++;
                return entry;
            });
            lock.lock();
            try {
                return edit(path, file, edits, eclipseCharset);
            } finally {
                lock.unlock();
                LOCKS.computeIfPresent(file, (key, current) -> --current.users == 0 ? null : current);
            }
        } catch (IOException | RuntimeException error) {
            return failure(error.getClass().getSimpleName() + ": "
                    + (error.getMessage() == null ? "unknown error" : error.getMessage()));
        }
    }

    /** {@code users} counts holders and waiters; it changes only inside atomic LOCKS updates. */
    private static final class FileLock extends ReentrantLock {
        private static final long serialVersionUID = 1L;
        private int users;
    }

    /** Runs while the lock of {@code file}, the real path of {@code path}, is held. */
    private static Map<String, Object> edit(Path path, Path file, List<Object> edits,
            Function<Path, Charset> eclipseCharset) throws IOException {
        if (!sameTarget(path, file)) {
            return changedDuringEdit(path);
        }
        byte[] original = readBounded(file);
        Decoded decoded = decode(original, charsetOrNull(eclipseCharset, path));
        if (decoded == null) {
            return failure("Cannot determine the character encoding safely (not valid UTF-8, the Eclipse "
                    + "file encoding, MS932 or EUC-JP). The file was not changed.");
        }
        String lineEnding = dominantLineEnding(decoded.text());
        String text = decoded.text();
        List<String> applied = new ArrayList<>();
        for (int index = 0; index < edits.size(); index++) {
            Map<String, Object> edit = JsonValues.object(edits.get(index));
            String oldText = JsonValues.string(edit.get("oldText"));
            String newText = JsonValues.string(edit.get("newText"));
            if (oldText == null || oldText.isEmpty() || newText == null
                    || oldText.length() > MAX_TEXT || newText.length() > MAX_TEXT) {
                return failure("Edit " + (index + 1) + ": oldText must be non-empty and texts at most "
                        + MAX_TEXT + " characters. The file was not changed.");
            }
            String from = withLineEnding(oldText, lineEnding);
            String to = withLineEnding(newText, lineEnding);
            int count = occurrences(text, from);
            boolean replaceAll = Boolean.TRUE.equals(edit.get("replaceAll"));
            if (count == 0) {
                return failure("Edit " + (index + 1) + ": oldText was not found (after earlier edits). "
                        + "Re-read the file with read_file and copy the text exactly. The file was not changed.");
            }
            if (count > 1 && !replaceAll) {
                return failure("Edit " + (index + 1) + ": oldText occurs " + count + " times. Add surrounding "
                        + "context to make it unique or set replaceAll. The file was not changed.");
            }
            text = replaceAll ? text.replace(from, to) : replaceFirst(text, from, to);
            applied.add("edit " + (index + 1) + ": " + (replaceAll ? count : 1) + " replacement(s)");
        }
        byte[] encoded;
        try {
            encoded = encode(text, decoded);
        } catch (CharacterCodingException unmappable) {
            return failure("The new text contains characters that " + decoded.label() + " cannot represent "
                    + "(for example emoji or characters outside JIS). Use escapes or other characters. "
                    + "The file was not changed.");
        }
        if (java.util.Arrays.equals(encoded, original)) {
            return success(path + ": no change (" + decoded.label() + ")");
        }
        if (!replaceUnchanged(path, file, original, encoded)) {
            return changedDuringEdit(path);
        }
        return success(path + ": edited, encoding " + decoded.label() + ", line endings "
                + ("\r\n".equals(lineEnding) ? "CRLF" : "LF") + " preserved; " + String.join(", ", applied));
    }

    /** Decoded text and how to encode it back byte-for-byte compatibly. */
    record Decoded(String text, Charset charset, boolean bom, String label) {
    }

    /**
     * Valid non-ASCII UTF-8 is unambiguous and always wins. Otherwise the Eclipse
     * encoding is authoritative when it decodes the bytes strictly, followed by
     * MS932 and EUC-JP. Lossy decoding is never used for writing.
     */
    static Decoded decode(byte[] bytes, Charset eclipseCharset) {
        boolean bom = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF;
        if (bom) {
            String text = strict(StandardCharsets.UTF_8, bytes, 3);
            return text == null ? null : new Decoded(text, StandardCharsets.UTF_8, true, "UTF-8 with BOM");
        }
        String utf8 = strict(StandardCharsets.UTF_8, bytes, 0);
        boolean ascii = true;
        for (byte value : bytes) {
            if (value < 0) {
                ascii = false;
                break;
            }
        }
        if (utf8 != null && !ascii) {
            return new Decoded(utf8, StandardCharsets.UTF_8, false, "UTF-8");
        }
        if (ascii) {
            // New non-ASCII text must follow the encoding Eclipse expects for this file.
            Charset target = eclipseCharset == null ? StandardCharsets.UTF_8 : eclipseCharset;
            return new Decoded(utf8, target, false, label(target) + " (file is currently ASCII only)");
        }
        LinkedHashSet<Charset> candidates = new LinkedHashSet<>();
        if (eclipseCharset != null && !StandardCharsets.UTF_8.equals(eclipseCharset)) {
            candidates.add(eclipseCharset);
        }
        candidates.add(MS932);
        candidates.add(EUC_JP);
        for (Charset candidate : candidates) {
            String text = strict(candidate, bytes, 0);
            if (text != null) {
                return new Decoded(text, candidate, false, label(candidate));
            }
        }
        return null;
    }

    private static String label(Charset charset) {
        if (MS932.equals(charset) || "Shift_JIS".equalsIgnoreCase(charset.name())) {
            return "MS932 (Shift_JIS)";
        }
        return charset.displayName();
    }

    private static String strict(Charset charset, byte[] bytes, int offset) {
        try {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException error) {
            return null;
        }
    }

    static byte[] encode(String text, Decoded decoded) throws CharacterCodingException {
        CharsetEncoder encoder = decoded.charset().newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer buffer = encoder.encode(CharBuffer.wrap(text));
        byte[] body = new byte[buffer.remaining()];
        buffer.get(body);
        if (!decoded.bom()) {
            return body;
        }
        byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 0, withBom, 3, body.length);
        return withBom;
    }

    static String dominantLineEnding(String text) {
        int crlf = 0;
        int lf = 0;
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '\n') {
                if (index > 0 && text.charAt(index - 1) == '\r') crlf++;
                else lf++;
            }
        }
        return crlf > lf ? "\r\n" : "\n";
    }

    static String withLineEnding(String value, String lineEnding) {
        String normalized = value.replace("\r\n", "\n");
        return "\n".equals(lineEnding) ? normalized : normalized.replace("\n", lineEnding);
    }

    private static int occurrences(String text, String value) {
        int count = 0;
        for (int index = text.indexOf(value); index >= 0; index = text.indexOf(value, index + value.length())) {
            count++;
        }
        return count;
    }

    private static String replaceFirst(String text, String from, String to) {
        int index = text.indexOf(from);
        return text.substring(0, index) + to + text.substring(index + from.length());
    }

    private static Charset charsetOrNull(Function<Path, Charset> resolver, Path path) {
        if (resolver == null) {
            return null;
        }
        try {
            return resolver.apply(path);
        } catch (RuntimeException error) {
            return null;
        }
    }

    private static byte[] readBounded(Path path) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes((int) MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES) {
                throw new IOException("File exceeds 4 MiB; edit_file is limited to source-sized text files");
            }
            for (byte value : bytes) {
                if (value == 0) {
                    throw new IOException("Binary file (contains NUL bytes); not edited");
                }
            }
            return bytes;
        }
    }

    private static Map<String, Object> changedDuringEdit(Path path) {
        return failure("The file was changed by something else while it was being edited: " + path
                + ". Your edit was not saved. Re-read the file with read_file and try again.");
    }

    private static boolean sameTarget(Path requested, Path target) throws IOException {
        try {
            return requested.toRealPath().equals(target);
        } catch (java.nio.file.NoSuchFileException deleted) {
            return false;
        }
    }

    /**
     * Saves only if the requested path still names the same file and its bytes are unchanged.
     * A write or rename by another program between these checks and the move is not detected.
     */
    private static boolean replaceUnchanged(Path requested, Path path, byte[] original, byte[] content)
            throws IOException {
        Path temporary = Files.createTempFile(path.getParent(), "." + path.getFileName(), ".codex-edit");
        try {
            Files.write(temporary, content);
            try {
                // Keep e.g. the executable bit of scripts on macOS/Linux.
                Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(path));
            } catch (UnsupportedOperationException | IOException windows) {
                // DOS attributes are not carried over; Windows has no permission bits to lose here.
            }
            // The original target can still exist after a link was removed or renamed.
            if (!sameContent(path, original) || !sameTarget(requested, path)) {
                return false;
            }
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** A deleted file counts as changed, so that saving does not bring it back. */
    private static boolean sameContent(Path path, byte[] expected) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            return java.util.Arrays.equals(input.readNBytes(expected.length + 1), expected);
        } catch (java.nio.file.NoSuchFileException deleted) {
            return false;
        }
    }

    private static Map<String, Object> success(String value) {
        return Map.of("success", true, "contentItems", List.of(Map.of("type", "inputText", "text", value)));
    }

    private static Map<String, Object> failure(String value) {
        return Map.of("success", false, "contentItems", List.of(Map.of("type", "inputText", "text", value)));
    }
}
