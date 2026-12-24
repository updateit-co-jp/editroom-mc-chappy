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
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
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
    /** Applies to the file read and to the result, so a saved file can always be edited again. */
    private static final long MAX_FILE_BYTES = 4L * 1024L * 1024L;
    // Bound alternate streams / extended attributes just like file content.
    private static final int MAX_ATTRIBUTE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ATTRIBUTES = 256;
    // macOS itself assigns these; applications can neither copy nor remove them.
    // Comparing them would refuse ordinary edits, so leave them to the system.
    private static final Set<String> SYSTEM_ATTRIBUTES = Set.of("com.apple.provenance", "com.apple.macl");
    private static final String TOO_LARGE = "The result would exceed 4 MiB; edit_file is limited to "
            + "source-sized text files. The file was not changed.";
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
                                + "and written atomically in the file's original encoding. Known hard-linked files "
                                + "are refused. The file, and the text after each edit, may be at most 4 MiB. "
                                + "User-defined attributes are retained where exposed by the filesystem. "
                                + "Use this instead of "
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
        return execute(scope, tool, arguments, eclipseCharset, null);
    }

    /** Explicit file/folder/project settings override guesses; inherited defaults are only hints. */
    public static Map<String, Object> execute(ProjectScope scope, String tool, Map<String, Object> arguments,
            Function<Path, Charset> defaultCharset, java.util.function.BiFunction<Path, byte[], Charset> explicitCharset) {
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
                return edit(path, file, edits, defaultCharset, explicitCharset);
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
            Function<Path, Charset> defaultCharset, java.util.function.BiFunction<Path, byte[], Charset> explicitCharset) throws IOException {
        if (!sameTarget(path, file)) {
            return changedDuringEdit(path);
        }
        byte[] original = readBounded(file);
        Charset explicit = explicitCharset == null ? null : explicitCharset.apply(path, original);
        Decoded decoded = decode(original, explicit, explicit == null ? charsetOrNull(defaultCharset, path) : null);
        if (decoded == null) {
            if (explicit != null) return failure("Contents conflict with the explicitly configured Eclipse encoding "
                    + explicit.displayName() + ". The file was not changed.");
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
            // Every supported encoding needs at least one byte per char, so a text with more chars than
            // the byte limit cannot fit. Check that before allocating, then the encoded size.
            long length = text.length() + (long) count * ((long) to.length() - from.length());
            if (length > MAX_FILE_BYTES) {
                return failure("Edit " + (index + 1) + ": " + TOO_LARGE);
            }
            text = replaceAll ? text.replace(from, to) : replaceFirst(text, from, to);
            if (exceedsLimit(text, decoded)) {
                return failure("Edit " + (index + 1) + ": " + TOO_LARGE);
            }
            applied.add("edit " + (index + 1) + ": " + (replaceAll ? count : 1) + " replacement(s)");
        }
        if (text.equals(decoded.text())) {
            return success(path + ": no change (" + decoded.label() + ")");
        }
        byte[] encoded;
        try {
            encoded = encode(text, decoded);
            if (!Arrays.equals(original, encode(decoded.text(), decoded))) {
                encoded = preserveOriginalBytes(original, decoded, text);
            }
            if (encoded != null && encoded.length > MAX_FILE_BYTES) {
                return failure(TOO_LARGE);
            }
            // Some encoders accept compatibility characters without round-tripping them.
            if (encoded == null || !text.equals(strict(decoded.charset(), encoded, decoded.bom() ? 3 : 0))) {
                return failure("This edit cannot preserve the original bytes or characters in " + decoded.label()
                        + ". Use a narrower edit or review the file in Eclipse. The file was not changed.");
            }
        } catch (CharacterCodingException unmappable) {
            return failure("The new text contains characters that " + decoded.label() + " cannot represent "
                    + "(for example emoji or characters outside JIS). Use escapes or other characters. "
                    + "The file was not changed.");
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
     * An explicit Eclipse resource charset is authoritative; implicit defaults are only hints.
     * Guess only without an explicit setting. A contradictory BOM must not silently convert a file.
     */
    static Decoded decode(byte[] bytes, Charset explicit, Charset hint) {
        boolean bom = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF;
        if (bom && explicit != null && !StandardCharsets.UTF_8.equals(explicit)) {
            return null;
        }
        List<Charset> candidates;
        if (explicit != null || bom) {
            candidates = List.of(bom ? StandardCharsets.UTF_8 : explicit);
        } else {
            // Content type and workspace defaults may be wrong. Keep the legacy BOM/UTF-8
            // detection for non-ASCII text; new text in an ASCII file follows the Eclipse hint.
            boolean ascii = true;
            for (byte b : bytes) if (b < 0) { ascii = false; break; }
            candidates = new ArrayList<>();
            if (!ascii || hint == null) candidates.add(StandardCharsets.UTF_8);
            if (hint != null && !candidates.contains(hint)) candidates.add(hint);
            if (ascii && !candidates.contains(StandardCharsets.UTF_8)) candidates.add(StandardCharsets.UTF_8);
            if (!candidates.contains(MS932)) candidates.add(MS932);
            if (!candidates.contains(EUC_JP)) candidates.add(EUC_JP);
        }
        for (Charset charset : candidates) {
            String text = strict(charset, bytes, bom ? 3 : 0);
            if (text != null) {
                return new Decoded(text, charset, bom, bom ? "UTF-8 with BOM" : label(charset));
            }
        }
        return null;
    }

    /**
     * A legacy encoding may have several byte sequences for one character (e.g. Windows-31J).
     * Keep the untouched prefix and suffix verbatim. If the changed interval itself contains
     * non-round-trippable bytes, don't guess which spellings the caller intended to retain.
     */
    private static byte[] preserveOriginalBytes(byte[] original, Decoded decoded, String changed)
            throws CharacterCodingException {
        String source = decoded.text();
        int first = 0;
        while (first < source.length() && first < changed.length()
                && source.charAt(first) == changed.charAt(first)) first++;
        int oldEnd = source.length(), newEnd = changed.length();
        while (oldEnd > first && newEnd > first
                && source.charAt(oldEnd - 1) == changed.charAt(newEnd - 1)) {
            oldEnd--;
            newEnd--;
        }
        Charset cs = decoded.charset();
        if (decoded.bom()) return null; // Valid UTF-8 with BOM already round-trips exactly.
        byte[] prefix = encodeBody(source.substring(0, first), cs);
        byte[] suffix = encodeBody(source.substring(oldEnd), cs);
        int left = prefix.length, right = original.length - suffix.length;
        if (left > right || !source.substring(0, first).equals(strict(cs, original, 0, left))
                || !source.substring(oldEnd).equals(strict(cs, original, right, original.length))) return null;
        byte[] oldMiddle = encodeBody(source.substring(first, oldEnd), cs);
        if (!Arrays.equals(original, left, right, oldMiddle, 0, oldMiddle.length)) return null;
        byte[] middle = encodeBody(changed.substring(first, newEnd), cs);
        byte[] result = Arrays.copyOf(original, left + middle.length + suffix.length);
        System.arraycopy(middle, 0, result, left, middle.length);
        System.arraycopy(original, right, result, left + middle.length, suffix.length);
        return result;
    }

    private static String label(Charset charset) {
        if (MS932.equals(charset)) {
            return "MS932 (Shift_JIS)";
        }
        return charset.displayName();
    }

    private static String strict(Charset charset, byte[] bytes, int offset) {
        return strict(charset, bytes, offset, bytes.length);
    }

    private static String strict(Charset charset, byte[] bytes, int offset, int end) {
        try {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, end - offset)).toString();
        } catch (CharacterCodingException error) {
            return null;
        }
    }

    static byte[] encode(String text, Decoded decoded) throws CharacterCodingException {
        byte[] body = encodeBody(text, decoded.charset());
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

    /**
     * Counts the encoded bytes without keeping them. Unmappable characters count as their replacement:
     * a later edit may still remove them, and the final text is encoded strictly.
     */
    private static boolean exceedsLimit(String text, Decoded decoded) {
        long limit = MAX_FILE_BYTES - (decoded.bom() ? 3 : 0);
        CharsetEncoder encoder = decoded.charset().newEncoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        if (text.length() * (double) encoder.maxBytesPerChar() <= limit) {
            return false;
        }
        CharBuffer input = CharBuffer.wrap(text);
        ByteBuffer buffer = ByteBuffer.allocate(8192);
        long bytes = 0;
        while (encoder.encode(input, buffer, true).isOverflow()) {
            bytes += buffer.position();
            if (bytes > limit) return true;
            buffer.clear();
        }
        bytes += buffer.position();
        buffer.clear();
        encoder.flush(buffer);
        return bytes + buffer.position() > limit;
    }

    private static byte[] encodeBody(String text, Charset charset) throws CharacterCodingException {
        CharsetEncoder encoder = charset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer buffer = encoder.encode(CharBuffer.wrap(text));
        byte[] body = new byte[buffer.remaining()];
        buffer.get(body);
        return body;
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
        if (!sameContent(path, original) || !sameTarget(requested, path)) {
            return false;
        }
        requireSingleKnownLink(path);
        Map<String, byte[]> attributes = userAttributes(path);
        Path temporary = Files.createTempFile(path.getParent(), "." + path.getFileName(), ".codex-edit");
        try {
            Files.write(temporary, content);
            copyUserAttributes(temporary, attributes);
            if (Files.getFileStore(path).supportsFileAttributeView(PosixFileAttributeView.class)) {
                // Do not silently lose permissions if reading or copying them fails.
                var source = Files.readAttributes(path, java.nio.file.attribute.PosixFileAttributes.class);
                var target = Files.getFileAttributeView(temporary, PosixFileAttributeView.class);
                var initial = target.readAttributes();
                if (!initial.group().equals(source.group())) target.setGroup(source.group());
                if (!initial.owner().equals(source.owner())) target.setOwner(source.owner());
                target.setPermissions(source.permissions());
            }
            // The original target can still exist after a link was removed or renamed.
            if (!sameContent(path, original) || !sameTarget(requested, path)) {
                return false;
            }
            if (!sameUserAttributes(attributes, userAttributes(path))) {
                throw new IOException("File attributes changed during editing. The file was not changed.");
            }
            requireSingleKnownLink(path);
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

    /**
     * Unix providers expose the inode's link count. Updating just one name by
     * renaming a temporary file would silently separate it from the others.
     * The portable Windows provider does not expose a link count; do not
     * pretend that a fileKey (its inode-like identity) alone gives this information.
     */
    private static void requireSingleKnownLink(Path path) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("unix")) {
            Object links = Files.getAttribute(path, "unix:nlink");
            if (!(links instanceof Number count) || count.longValue() != 1) {
                throw new IOException("Cannot atomically edit a file with multiple hard links. The file was not changed.");
            }
        }
    }

    /** Snapshot only the attributes exposed by the standard user-defined view. */
    private static Map<String, byte[]> userAttributes(Path path) throws IOException {
        if (!Files.getFileStore(path).supportsFileAttributeView(UserDefinedFileAttributeView.class)) {
            return Map.of();
        }
        var view = Files.getFileAttributeView(path, UserDefinedFileAttributeView.class);
        List<String> names = editableAttributes(view.list());
        if (names.size() > MAX_ATTRIBUTES) {
            throw new IOException("Too many user-defined file attributes. The file was not changed.");
        }
        Map<String, byte[]> attributes = new LinkedHashMap<>();
        int remaining = MAX_ATTRIBUTE_BYTES;
        for (String name : names) {
            int size = view.size(name);
            if (size < 0 || size > remaining) {
                throw new IOException("File attributes exceed the native edit limit. The file was not changed.");
            }
            ByteBuffer bytes = ByteBuffer.allocate(size);
            if (view.read(name, bytes) != size || view.size(name) != size) {
                throw new IOException("File attribute changed while reading it. The file was not changed.");
            }
            attributes.put(name, bytes.array());
            remaining -= size;
        }
        return attributes;
    }

    static List<String> editableAttributes(List<String> names) {
        return names.stream().filter(name -> !SYSTEM_ATTRIBUTES.contains(name)).toList();
    }

    private static void copyUserAttributes(Path target, Map<String, byte[]> attributes) throws IOException {
        if (!Files.getFileStore(target).supportsFileAttributeView(UserDefinedFileAttributeView.class)) {
            if (!attributes.isEmpty()) {
                throw new IOException("File attributes cannot be copied. The file was not changed.");
            }
            return;
        }
        var view = Files.getFileAttributeView(target, UserDefinedFileAttributeView.class);
        for (String existing : editableAttributes(view.list())) {
            if (!attributes.containsKey(existing)) view.delete(existing);
        }
        for (var attribute : attributes.entrySet()) {
            if (view.write(attribute.getKey(), ByteBuffer.wrap(attribute.getValue())) != attribute.getValue().length) {
                throw new IOException("File attribute could not be copied completely. The file was not changed.");
            }
        }
        if (!sameUserAttributes(attributes, userAttributes(target))) {
            throw new IOException("File attributes could not be preserved. The file was not changed.");
        }
    }

    private static boolean sameUserAttributes(Map<String, byte[]> left, Map<String, byte[]> right) {
        return left.keySet().equals(right.keySet()) && left.entrySet().stream()
                .allMatch(entry -> Arrays.equals(entry.getValue(), right.get(entry.getKey())));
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
