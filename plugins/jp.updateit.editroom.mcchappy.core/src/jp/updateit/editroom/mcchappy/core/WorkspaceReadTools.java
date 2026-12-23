package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Native, read-only workspace tools. They never start a shell or a process, so
 * Windows sandbox process-creation failures cannot prevent source inspection.
 * The immutable per-turn ProjectScope is authoritative even with a hidden View.
 */
public final class WorkspaceReadTools {
    public static final String NAMESPACE = "eclipse_workspace";
    private static final int MAX_RESULTS = 200;
    private static final int MAX_VISITED_FILES = 30_000;
    private static final long MAX_SEARCH_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_FILE_BYTES = 1024L * 1024L;
    private static final int MAX_OUTPUT = 24_000;
    private static final int MAX_QUERY = 256;
    private static final int MAX_GLOBS = 16;

    private WorkspaceReadTools() { }

    /** Always registered; no preference or optional JDT bundle is required. */
    public static List<Map<String, Object>> definitions() {
        return List.of(Map.of(
                "type", "namespace", "name", NAMESPACE,
                "description", "Built-in, always-available read-only Eclipse workspace filesystem tools. "
                        + "Use these instead of PowerShell/rg/cat/Get-Content/dir when locating or reading "
                        + "workspace files, especially on Windows where sandboxed process creation can fail. "
                        + "No shell, execution approval, or additional permission is needed.",
                "tools", List.of(
                        function("list_files", "Find filenames recursively in the Eclipse workspace or any open "
                                        + "Eclipse project (including linked projects). 'globs' match filenames "
                                        + "or workspace-relative paths, like rg --files -g. Read-only, no shell.",
                                properties("path", string("Directory, default '.' for workspace root"),
                                        "globs", Map.of("type", "array", "items", string("Filename glob"),
                                                "maxItems", MAX_GLOBS),
                                        "limit", integer("Maximum matching files", 1, MAX_RESULTS)),
                                List.of()),
                        function("search_text", "Search source files for a literal text string, returning "
                                        + "matching filename, line number and text. Read-only, no shell.",
                                properties("path", string("Directory or file, relative to workspace root"),
                                        "query", string("Literal text to find (not regular expression)"),
                                        "ignoreCase", Map.of("type", "boolean"),
                                        "limit", integer("Maximum matching lines", 1, MAX_RESULTS)),
                                List.of("query")),
                        function("read_file", "Read an existing workspace text file, with line numbers. "
                                        + "Supports UTF-8, MS932 and EUC-JP (using the Eclipse file encoding) and reports the detected "
                                        + "encoding (UTF-8, UTF-8 with BOM, MS932 or ASCII) in the header, "
                                        + "so use it to check a file's character encoding. Read-only, no shell.",
                                properties("path", string("Workspace-relative, open-project-relative or "
                                                + "absolute path to an existing text file"),
                                        "startLine", integer("Starting line, 1-based", 1, 1_000_000),
                                        "maxLines", integer("Maximum lines to return", 1, 400)),
                                List.of("path")))));
    }

    private static Map<String, Object> function(
            String name, String description, Map<String, Object> properties, List<String> required) {
        return Map.of("type", "function", "name", name, "description", description,
                "deferLoading", false, "inputSchema", Map.of("type", "object",
                        "properties", properties, "required", required, "additionalProperties", false));
    }

    private static Map<String, Object> string(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static Map<String, Object> integer(String description, int min, int max) {
        return Map.of("type", "integer", "description", description, "minimum", min, "maximum", max);
    }

    private static Map<String, Object> properties(Object... pairs) {
        LinkedHashMap<String, Object> value = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            value.put((String) pairs[index], pairs[index + 1]);
        }
        return Map.copyOf(value);
    }

    public static boolean handles(ServerRequest request) {
        return request != null && "item/tool/call".equals(request.method())
                && NAMESPACE.equals(JsonValues.string(JsonValues.object(request.params()).get("namespace")));
    }

    /** Returns a standard dynamic-tool response (never a shell approval). */
    public static Map<String, Object> execute(ProjectScope scope, String tool, Map<String, Object> arguments) {
        return execute(scope, tool, arguments, null);
    }

    /**
     * @param eclipseCharset the encoding Eclipse uses for a path, or null; read_file
     *        then decodes and labels files exactly as edit_file will write them
     */
    public static Map<String, Object> execute(ProjectScope scope, String tool, Map<String, Object> arguments,
            java.util.function.Function<Path, java.nio.charset.Charset> eclipseCharset) {
        return execute(scope, tool, arguments, eclipseCharset, null);
    }

    public static Map<String, Object> execute(ProjectScope scope, String tool, Map<String, Object> arguments,
            java.util.function.Function<Path, java.nio.charset.Charset> defaultCharset,
            java.util.function.BiFunction<Path, byte[], java.nio.charset.Charset> explicitCharset) {
        if (scope == null || scope.workspaceRoot() == null) {
            return failure("Eclipse workspace root is not available");
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        if (!List.of("list_files", "search_text", "read_file").contains(tool)) {
            return failure("Unknown workspace read tool: " + tool);
        }
        try {
            Path path = resolve(scope, JsonValues.string(args.get("path")));
            if (!scope.allowsWorkspaceRead(path)) {
                return failure("Path is outside the Eclipse workspace and open-project read scope");
            }
            return switch (tool) {
            case "list_files" -> listFiles(scope, path, args);
            case "search_text" -> searchText(scope, path, args);
            case "read_file" -> readFile(scope, path, args, explicitCharset, defaultCharset);
            default -> failure("Unsupported workspace read tool");
            };
        } catch (IOException | RuntimeException error) {
            return failure(error.getClass().getSimpleName() + ": " + safeError(error));
        }
    }

    /**
     * Shared with the edit tool (and MULTIPLE task scopes) so all accept the same
     * workspace/project-relative paths, including linked projects outside the workspace.
     */
    public static Path resolvePath(ProjectScope scope, String raw) {
        return resolve(scope, raw);
    }

    private static Path resolve(ProjectScope scope, String raw) {
        String input = raw == null || raw.isBlank() ? "." : raw;
        if (input.length() > 4096 || input.chars().anyMatch(c -> c < 32 || c == 127)) {
            throw new IllegalArgumentException("Invalid workspace path");
        }
        Path direct = Path.of(input);
        if (direct.isAbsolute() && scope.allowsWorkspaceRead(direct)) {
            return direct.toAbsolutePath().normalize();
        }
        String workspacePath = input.replace('\\', '/');
        String relativeProjectPath = workspacePath.startsWith("/")
                ? workspacePath.substring(1) : workspacePath;
        for (ProjectScope.ProjectRoot project : scope.readableProjects()) {
            if (relativeProjectPath.equals(project.name())) {
                return project.path();
            }
            if (relativeProjectPath.startsWith(project.name() + "/")) {
                return project.path().resolve(relativeProjectPath.substring(project.name().length() + 1))
                        .toAbsolutePath().normalize();
            }
        }
        return (direct.isAbsolute() ? direct : scope.workspaceRoot().resolve(direct))
                .toAbsolutePath().normalize();
    }

    private static Map<String, Object> listFiles(ProjectScope scope, Path root, Map<String, Object> args)
            throws IOException {
        if (!Files.isDirectory(root)) {
            return failure("Directory does not exist: " + root);
        }
        ArrayList<PathMatcher> matchers = new ArrayList<>();
        for (Object raw : JsonValues.array(args.get("globs"))) {
            if (matchers.size() >= MAX_GLOBS || !(raw instanceof String glob)
                    || glob.isBlank() || glob.length() > 256 || glob.indexOf('\\') >= 0) {
                return failure("Invalid filename glob or more than 16 glob patterns");
            }
            matchers.add(root.getFileSystem().getPathMatcher("glob:" + glob));
        }
        int limit = boundedInt(args.get("limit"), 100, 1, MAX_RESULTS);
        ArrayList<String> found = new ArrayList<>();
        SearchBudget budget = new SearchBudget();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                return budget.visited >= MAX_VISITED_FILES || found.size() >= limit
                        ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (budget.visited++ >= MAX_VISITED_FILES || found.size() >= limit) {
                    budget.truncated = true;
                    return FileVisitResult.TERMINATE;
                }
                if (!attributes.isRegularFile() || !scope.allowsWorkspaceRead(file)) {
                    return FileVisitResult.CONTINUE;
                }
                Path relative = root.relativize(file);
                if (matchers.isEmpty() || matchers.stream().anyMatch(
                        matcher -> matcher.matches(file.getFileName()) || matcher.matches(relative))) {
                    found.add(file.toString());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException error) {
                return FileVisitResult.CONTINUE;
            }
        });
        return success(truncate("Files matching requested patterns under " + root + ":\n"
                + String.join("\n", found) + "\n(" + found.size() + " returned, " + budget.visited
                + " inspected" + (budget.truncated || found.size() >= limit ? "; limit reached" : "") + ")",
                MAX_OUTPUT));
    }

    private static Map<String, Object> searchText(ProjectScope scope, Path root, Map<String, Object> args)
            throws IOException {
        String query = JsonValues.string(args.get("query"));
        if (query == null || query.isBlank() || query.length() > MAX_QUERY
                || query.indexOf('\n') >= 0 || query.indexOf('\r') >= 0) {
            return failure("A nonblank literal query of at most 256 characters is required");
        }
        if (!Files.isRegularFile(root) && !Files.isDirectory(root)) {
            return failure("File or directory does not exist: " + root);
        }
        int limit = boundedInt(args.get("limit"), 100, 1, MAX_RESULTS);
        boolean ignoreCase = JsonValues.booleanValue(args.get("ignoreCase"));
        String needle = ignoreCase ? query.toLowerCase(Locale.ROOT) : query;
        SearchBudget budget = new SearchBudget();
        StringBuilder output = new StringBuilder("Literal matches for '").append(query).append("':\n");
        java.util.function.Consumer<Path> searchOne = file -> {
            if (budget.visited++ >= MAX_VISITED_FILES || budget.bytes >= MAX_SEARCH_BYTES
                    || budget.results >= limit || output.length() >= MAX_OUTPUT) {
                budget.truncated = true;
                return;
            }
            if (!Files.isRegularFile(file) || !scope.allowsWorkspaceRead(file)) {
                return;
            }
            try {
                long size = Files.size(file);
                if (size > MAX_FILE_BYTES || size > MAX_SEARCH_BYTES - budget.bytes) {
                    return;
                }
                budget.bytes += size;
                String data = readText(file);
                if (data == null) {
                    return;
                }
                int lineNumber = 0;
                for (String line : data.split("\\R", -1)) {
                    lineNumber++;
                    String candidate = ignoreCase ? line.toLowerCase(Locale.ROOT) : line;
                    if (candidate.contains(needle)) {
                        if (budget.results >= limit || output.length() >= MAX_OUTPUT - 280) {
                            budget.truncated = true;
                            break;
                        }
                        budget.results++;
                        output.append(file).append(':').append(lineNumber).append(':')
                                .append(truncate(line, 240)).append('\n');
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // A changing or unreadable source file must not abort the scan.
            }
        };
        if (Files.isRegularFile(root)) {
            searchOne.accept(root);
        } else {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return budget.truncated ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) {
                        searchOne.accept(file);
                    }
                    return budget.truncated ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException error) {
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        output.append('(').append(budget.results).append(" lines, ").append(budget.visited)
                .append(" files visited").append(budget.truncated ? "; truncated" : "").append(')');
        return success(truncate(output.toString(), MAX_OUTPUT));
    }

    private static Map<String, Object> readFile(ProjectScope scope, Path path, Map<String, Object> args,
            java.util.function.BiFunction<Path, byte[], java.nio.charset.Charset> explicitResolver,
            java.util.function.Function<Path, java.nio.charset.Charset> hintResolver)
            throws IOException {
        if (!Files.isRegularFile(path) || !scope.allowsWorkspaceRead(path)) {
            return failure("File is missing or not within the read-only workspace scope: " + path);
        }
        if (Files.size(path) > MAX_FILE_BYTES) {
            return failure("File exceeds 1 MiB; narrow the request or use text search");
        }
        DecodedText decoded = decodeText(path, explicitResolver, hintResolver);
        if (decoded == null) {
            return failure("Not a supported text file: " + path);
        }
        String data = decoded.text();
        int startLine = boundedInt(args.get("startLine"), 1, 1, 1_000_000);
        int maxLines = boundedInt(args.get("maxLines"), 160, 1, 400);
        String[] lines = data.split("\\R", -1);
        if (startLine > lines.length) {
            return success(path + ": requested startLine " + startLine + " exceeds " + lines.length + " lines");
        }
        StringBuilder output = new StringBuilder(path + " (" + lines.length + " lines, encoding: "
                + decoded.encoding() + "):\n");
        int index = startLine - 1;
        for (; index < lines.length && index < startLine - 1 + maxLines; index++) {
            String next = (index + 1) + ": " + lines[index] + '\n';
            if (output.length() + next.length() > MAX_OUTPUT - 80) {
                break;
            }
            output.append(next);
        }
        if (index < lines.length) {
            output.append("... truncated; use startLine to read subsequent lines");
        }
        return success(output.toString());
    }

    /** Decoded file text plus the encoding that decoded it, reported to the model by read_file. */
    private record DecodedText(String text, String encoding) {
    }

    private static String readText(Path file) throws IOException {
        DecodedText decoded = decodeText(file, null, null);
        return decoded == null ? null : decoded.text();
    }

    private static DecodedText decodeText(Path file, java.util.function.BiFunction<Path, byte[], java.nio.charset.Charset> explicitResolver,
            java.util.function.Function<Path, java.nio.charset.Charset> hintResolver) throws IOException {
        // Files.size() checked by the caller is only a snapshot. A source
        // modified concurrently (or a replaced file) can grow after that check.
        // Never read an unbounded replacement into memory before checking size.
        byte[] bytes;
        try (InputStream input = Files.newInputStream(file)) {
            bytes = input.readNBytes((int) MAX_FILE_BYTES + 1);
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new IOException("File grew beyond native read limit");
        }
        for (byte value : bytes) {
            if (value == 0) {
                return null;
            }
        }
        var explicit = explicitResolver == null ? null : explicitResolver.apply(file, bytes);
        var hint = explicit == null ? eclipseCharset(hintResolver, file) : null;
        WorkspaceEditTools.Decoded strict = WorkspaceEditTools.decode(bytes, explicit, hint);
        if (strict != null) {
            return new DecodedText(strict.text(), strict.label());
        }
        if (explicit != null) {
            throw new IOException("Contents conflict with the Eclipse encoding " + explicit.displayName()
                    + "; refusing to guess a different encoding.");
        }
        // With no Eclipse encoding, a lossy read is labelled and never used for editing.
        return new DecodedText(java.nio.charset.Charset.forName("windows-31j")
                .decode(ByteBuffer.wrap(bytes)).toString(),
                "MS932 (windows-31j) with undecodable bytes; edit_file refuses this file");

    }

    private static int boundedInt(Object value, int fallback, int minimum, int maximum) {
        long candidate = JsonValues.longValueOrDefault(value, fallback);
        return (int) Math.max(minimum, Math.min(maximum, candidate));
    }

    private static String truncate(String value, int limit) {
        return value.length() <= limit ? value : value.substring(0, limit - 1) + "…";
    }

    private static String safeError(Throwable error) {
        return truncate(error.getMessage() == null ? "unknown error" : error.getMessage(), 280);
    }

    private static java.nio.charset.Charset eclipseCharset(
            java.util.function.Function<Path, java.nio.charset.Charset> resolver, Path path) {
        if (resolver == null) {
            return null;
        }
        try {
            return resolver.apply(path);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static Map<String, Object> success(String value) {
        return Map.of("success", true, "contentItems", List.of(Map.of("type", "inputText", "text", value)));
    }

    private static Map<String, Object> failure(String value) {
        return Map.of("success", false, "contentItems", List.of(Map.of("type", "inputText", "text", value)));
    }

    private static final class SearchBudget {
        int visited;
        int results;
        long bytes;
        boolean truncated;
    }
}
