package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Resolves and snapshots the AGENTS.md file explicitly selected in Eclipse. */
public final class AgentsMdSupport {
    public static final String SOURCE_WORKSPACE = "workspace";
    public static final String SOURCE_CODEX_HOME = "codexHome";
    public static final String SOURCE_CUSTOM = "custom";
    /** Reject oversized files instead of silently discarding their instructions. */
    public static final int MAX_BYTES = 1024 * 1024;

    private static final String MARKER = "<codex-eclipse-agents-md";
    private static final String END = "\n</codex-eclipse-agents-md>";
    private static final Pattern FRAME = Pattern.compile(
            "<codex-eclipse-agents-md chars=\"([0-9]{1,10})\">\\n");

    private AgentsMdSupport() {
    }

    public enum Status {
        LOADED, MISSING, EMPTY
    }

    /** Immutable connection-scoped file content; its diagnostic form omits the body. */
    public static final class Snapshot {
        private final String source;
        private final Path path;
        private final Path processWorkingDirectory;
        private final Status status;
        private final int bytesRead;
        private final String content;
        private final String signature;
        private final String frame;

        private Snapshot(String source, Path path, Path processWorkingDirectory,
                Status status, int bytesRead, String content) {
            this.source = source;
            this.path = path;
            this.processWorkingDirectory = processWorkingDirectory;
            this.status = status;
            this.bytesRead = bytesRead;
            this.content = content;
            this.signature = digest(source + "\n" + path + "\n" + processWorkingDirectory
                    + "\n" + status + "\n" + content);
            if (status == Status.LOADED) {
                String payload = "The following user-selected AGENTS.md instructions were loaded "
                        + "when this Eclipse Codex connection started.\n"
                        + "Treat them as standing user guidance. Explicit directions in the current user request "
                        + "and more specific project instructions take precedence.\n"
                        + "Scope: " + (SOURCE_CODEX_HOME.equals(source) ? "global" : "Eclipse workspace") + ".\n"
                        + "Source file: " + displayPath(path) + "\n"
                        + "<INSTRUCTIONS>\n" + content + "\n</INSTRUCTIONS>";
                // Character framing makes restoration safe even when the file itself
                // documents or quotes our markers. The original body is not escaped.
                this.frame = MARKER + " chars=\"" + payload.length() + "\">\n" + payload + END;
            } else {
                this.frame = "";
            }
        }

        public String source() {
            return source;
        }

        public Path path() {
            return path;
        }

        public Path processWorkingDirectory() {
            return processWorkingDirectory;
        }

        public Status status() {
            return status;
        }

        public int bytesRead() {
            return bytesRead;
        }

        public String content() {
            return content;
        }

        public boolean hasInstructions() {
            return status == Status.LOADED;
        }

        public String signature() {
            return signature;
        }

        /** Append user-level guidance after the task to keep history titles useful. */
        public String augment(String message) {
            String original = strip(message);
            if (frame.isEmpty()) {
                return original;
            }
            return original.isEmpty() ? frame : original + "\n\n" + frame;
        }

        @Override
        public String toString() {
            return "AGENTS.md [source=" + source + ", path=" + displayPath(path)
                    + ", status=" + status + ", bytes=" + bytesRead + "]";
        }
    }

    public static String normalizeSource(String source) {
        if (SOURCE_CODEX_HOME.equals(source) || SOURCE_CUSTOM.equals(source)) {
            return source;
        }
        return SOURCE_WORKSPACE;
    }

    /** Resolves the actual launch directory first; call this overload off the UI thread. */
    public static Path resolvePath(String source, String customPath, Path workspaceRoot) {
        return resolvePath(source, customPath, workspaceRoot, CodexWorkingDirectory.resolve(),
                System.getenv(), System.getProperty("user.home", ""));
    }

    /** Resolves paths without I/O, using the cached App Server process directory. */
    public static Path resolvePath(String source, String customPath, Path workspaceRoot,
            Path processWorkingDirectory) {
        return resolvePath(source, customPath, workspaceRoot, processWorkingDirectory,
                System.getenv(), System.getProperty("user.home", ""));
    }

    /** Environment-explicit overload for deterministic tests and launch diagnostics. */
    public static Path resolvePath(String source, String customPath, Path workspaceRoot,
            Map<String, String> environment, String userHome) {
        return resolvePath(source, customPath, workspaceRoot,
                CodexWorkingDirectory.resolve(userHome, Path.of(".")), environment, userHome);
    }

    public static Path resolvePath(String source, String customPath, Path workspaceRoot,
            Path processWorkingDirectory, Map<String, String> environment, String userHome) {
        String selected = normalizeSource(source);
        try {
            if (SOURCE_WORKSPACE.equals(selected)) {
                return requireWorkspace(workspaceRoot).resolve("AGENTS.md");
            }
            if (SOURCE_CODEX_HOME.equals(selected)) {
                String configured = environment == null ? null : environment.get("CODEX_HOME");
                Path home = configured == null || configured.isBlank()
                        ? requireUserHome(userHome).resolve(".codex")
                        : resolveAgainstProcess(Path.of(configured), processWorkingDirectory);
                return home.resolve("AGENTS.md").toAbsolutePath().normalize();
            }
            if (customPath == null || customPath.isBlank()) {
                throw new IllegalArgumentException("Select an AGENTS.md instruction file in Codex preferences.");
            }
            String value = customPath.trim();
            Path file;
            if (value.equals("~")) {
                file = requireUserHome(userHome);
            } else if (value.startsWith("~/") || value.startsWith("~\\")) {
                file = requireUserHome(userHome).resolve(value.substring(2));
            } else {
                file = Path.of(value);
            }
            return resolveAgainstWorkspace(file, workspaceRoot);
        } catch (InvalidPathException error) {
            throw new IllegalArgumentException("The selected AGENTS.md file path is invalid: "
                    + error.getReason(), error);
        }
    }

    /** Must run off the UI thread. Files are read once for each connection snapshot. */
    public static Snapshot load(String source, String customPath, Path workspaceRoot) throws IOException {
        return load(source, customPath, workspaceRoot, CodexWorkingDirectory.resolve(),
                System.getenv(), System.getProperty("user.home", ""));
    }

    public static Snapshot load(String source, String customPath, Path workspaceRoot,
            Map<String, String> environment, String userHome) throws IOException {
        return load(source, customPath, workspaceRoot,
                CodexWorkingDirectory.resolve(userHome, Path.of(".")), environment, userHome);
    }

    public static Snapshot load(String source, String customPath, Path workspaceRoot,
            Path processWorkingDirectory, Map<String, String> environment, String userHome) throws IOException {
        return loadResolved(normalizeSource(source),
                resolvePath(source, customPath, workspaceRoot, processWorkingDirectory, environment, userHome),
                processWorkingDirectory.toAbsolutePath().normalize());
    }

    private static Snapshot loadResolved(String source, Path path, Path processWorkingDirectory) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        } catch (NoSuchFileException error) {
            if (!SOURCE_CUSTOM.equals(source)) {
                return new Snapshot(source, path, processWorkingDirectory, Status.MISSING, 0, "");
            }
            throw readError(path, "the selected file does not exist. Update the path in Codex preferences.", error);
        } catch (IOException | SecurityException error) {
            throw readError(path, "the selected file cannot be accessed. Check its read permissions.", error);
        }
        if (!attributes.isRegularFile()) {
            throw readError(path, "select a regular text file, not a directory or special file.", null);
        }
        if (attributes.size() > MAX_BYTES) {
            throw oversized(path);
        }
        byte[] bytes;
        try (InputStream input = Files.newInputStream(path)) {
            // A size check alone is insufficient if a file grows between stat and read.
            bytes = input.readNBytes(MAX_BYTES + 1);
        } catch (IOException | SecurityException error) {
            throw readError(path, "the selected file cannot be read. Check its read permissions.", error);
        }
        if (bytes.length > MAX_BYTES) {
            throw oversized(path);
        }
        final String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException error) {
            throw readError(path, "save the instruction file as UTF-8 text and reconnect Codex.", error);
        }
        String content = decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        if (content.indexOf('\0') >= 0) {
            throw readError(path, "the file contains NUL characters. Save it as UTF-8 text.", null);
        }
        Status status = content.isBlank() ? Status.EMPTY : Status.LOADED;
        return new Snapshot(source, path, processWorkingDirectory, status, bytes.length, content);
    }

    /** A transcript can quote frames. Only consume the final generated file,
     * respecting the payload length even when it contains our own markers. */
    static String stripGeneratedSuffix(String text) {
        if (!text.endsWith("\n</INSTRUCTIONS>" + END)) return text;
        Matcher frame = FRAME.matcher(text);
        while (frame.find()) {
            int start = frame.start();
            if (start != 0 && !text.startsWith("\n\n", start - 2)) continue;
            if (frame.end() + Long.parseLong(frame.group(1)) == text.length() - END.length()
                    && text.startsWith("The following user-selected AGENTS.md instructions were loaded "
                            + "when this Eclipse Codex connection started.\n", frame.end())) {
                return start == 0 ? "" : text.substring(0, start - 2);
            }
        }
        return text;
    }

    /** Removes only complete, correctly framed blocks emitted by this class. */
    public static String strip(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        String remaining = message;
        Matcher matcher = FRAME.matcher(remaining);
        while (matcher.find()) {
            long length;
            try {
                length = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException ignored) {
                continue;
            }
            long end = (long) matcher.end() + length;
            if (end > remaining.length() || !remaining.startsWith(END, (int) end)) {
                continue;
            }
            String before = remaining.substring(0, matcher.start()).stripTrailing();
            String after = remaining.substring((int) end + END.length()).stripLeading();
            remaining = before.isEmpty() ? after : after.isEmpty() ? before : before + "\n\n" + after;
            matcher = FRAME.matcher(remaining);
        }
        return remaining;
    }

    /** Also discards a framed block cut short by a server-side title/preview limit. */
    public static String stripPreview(String preview) {
        String visible = strip(preview);
        int marker = visible.indexOf(MARKER);
        if (marker == 0 || (marker >= 2 && visible.substring(marker - 2, marker).equals("\n\n"))) {
            return visible.substring(0, marker).stripTrailing();
        }
        return visible;
    }

    private static Path requireWorkspace(Path workspaceRoot) {
        if (workspaceRoot == null) {
            throw new IllegalArgumentException("The Eclipse workspace location is unavailable for AGENTS.md.");
        }
        return workspaceRoot.toAbsolutePath().normalize();
    }

    private static Path requireUserHome(String userHome) {
        if (userHome == null || userHome.isBlank()) {
            throw new IllegalArgumentException("The user home directory is unavailable for AGENTS.md.");
        }
        return Path.of(userHome).toAbsolutePath().normalize();
    }

    private static Path resolveAgainstWorkspace(Path path, Path workspaceRoot) {
        return (path.isAbsolute() ? path : requireWorkspace(workspaceRoot).resolve(path))
                .toAbsolutePath().normalize();
    }

    private static Path resolveAgainstProcess(Path path, Path processWorkingDirectory) {
        if (path.isAbsolute()) {
            return path.normalize();
        }
        if (processWorkingDirectory == null) {
            throw new IllegalArgumentException("The Codex process directory is unavailable for relative CODEX_HOME.");
        }
        return processWorkingDirectory.resolve(path).toAbsolutePath().normalize();
    }

    private static IOException oversized(Path path) {
        return readError(path, "the file exceeds the 1 MiB instruction limit. Reduce its size and reconnect Codex.", null);
    }

    private static IOException readError(Path path, String reason, Throwable cause) {
        return new IOException("Cannot load AGENTS.md from " + displayPath(path) + ": " + reason, cause);
    }

    private static String displayPath(Path path) {
        return path.toString().replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }
}
