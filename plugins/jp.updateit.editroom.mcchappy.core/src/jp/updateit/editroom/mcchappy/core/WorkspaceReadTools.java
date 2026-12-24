package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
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

import jp.updateit.editroom.mcchappy.core.svn.SvnCatText;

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
                                        + "matching filename, line number and text. Files exceeding 1 MiB or not reliably decodable are skipped; "
                                        + "the result reports incomplete searches. Read-only, no shell.",
                                properties("path", string("Directory or file, relative to workspace root"),
                                        "query", string("Literal text to find (not regular expression)"),
                                        "ignoreCase", Map.of("type", "boolean"),
                                        "limit", integer("Maximum matching lines", 1, MAX_RESULTS)),
                                List.of("query")),
                        function("read_file", "Read an existing workspace text file, with line numbers. "
                                        + "Supports UTF-8, MS932 and EUC-JP (using the Eclipse file encoding) and reports the detected "
                                        + "encoding in the header. Limited to files of at most 1 MiB, "
                                        + "so use it to check a file's character encoding. Read-only, no shell.",
                                properties("path", string("Workspace-relative, open-project-relative or "
                                                + "absolute path to an existing text file"),
                                        "startLine", integer("Starting line, 1-based", 1, 1_000_000),
                                        "startColumn", integer("Starting Unicode character on the first line, 1-based",
                                                1, (int) MAX_FILE_BYTES),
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
            case "search_text" -> searchText(scope, path, args, explicitCharset, defaultCharset);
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

    private static Map<String, Object> searchText(ProjectScope scope, Path root, Map<String, Object> args,
            java.util.function.BiFunction<Path, byte[], java.nio.charset.Charset> explicitResolver,
            java.util.function.Function<Path, java.nio.charset.Charset> hintResolver)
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
        boolean singleFile = Files.isRegularFile(root);
        java.util.function.Consumer<Path> searchOne = file -> {
            if (budget.visited >= MAX_VISITED_FILES || budget.bytes >= MAX_SEARCH_BYTES
                    || budget.results >= limit || output.length() >= MAX_OUTPUT - 512) {
                budget.truncated = true;
                return;
            }
            if (!scope.allowsWorkspaceRead(file)) {
                // Outside-scope entries are deliberately excluded, not searched.
                return;
            }
            budget.visited++;
            try {
                if (!Files.isRegularFile(file)) {
                    budget.skippedError++;
                    budget.note("File disappeared or is not readable");
                    return;
                }
                long size = Files.size(file);
                if (size > MAX_FILE_BYTES) {
                    budget.skippedSize++;
                    budget.note("File exceeds 1 MiB native search limit");
                    return;
                }
                long remaining = MAX_SEARCH_BYTES - budget.bytes;
                if (size > remaining) {
                    budget.skippedSize++;
                    budget.note("File exceeds remaining search byte budget");
                    return;
                }
                int allowed = (int) Math.min(MAX_FILE_BYTES, remaining);
                byte[] bytes = readUpTo(file, allowed);
                budget.bytes += bytes.length;
                if (bytes.length > allowed) {
                    budget.skippedSize++;
                    budget.note("File grew beyond native search limit");
                    return;
                }
                DecodedText decoded = decodeText(file, bytes, explicitResolver, hintResolver, false);
                if (decoded == null) {
                    budget.skippedText++;
                    budget.note("Not a supported text file or cannot decode reliably");
                    return;
                }
                budget.searched++;
                int lineNumber = 0;
                for (String line : SvnCatText.lines(decoded.text())) {
                    lineNumber++;
                    String candidate = ignoreCase ? line.toLowerCase(Locale.ROOT) : line;
                    if (candidate.contains(needle)) {
                        String result = file + ":" + lineNumber + ":" + truncate(line, 240) + '\n';
                        if (budget.results >= limit || output.length() + result.length() > MAX_OUTPUT - 512) {
                            budget.truncated = true;
                            break;
                        }
                        budget.results++;
                        output.append(result);
                    }
                }
            } catch (IOException | RuntimeException error) {
                // A changing or unreadable source file must not abort a directory scan.
                budget.skippedError++;
                budget.note(safeError(error));
            }
        };
        if (singleFile) {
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
                    if (budget.visited >= MAX_VISITED_FILES) {
                        budget.truncated = true;
                        return FileVisitResult.TERMINATE;
                    }
                    budget.visited++;
                    budget.skippedError++;
                    budget.note(safeError(error));
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        if (singleFile && budget.searched == 0) {
            return failure("File was not searched: " + (budget.firstSkip == null
                    ? "File missing or not readable" : budget.firstSkip));
        }
        boolean incomplete = budget.truncated || budget.searched != budget.visited || budget.skippedError != 0;
        output.append('(').append(budget.results).append(" lines, ").append(budget.visited)
                .append(" files visited, ").append(budget.searched).append(" files searched");
        if (incomplete) {
            output.append("; incomplete search: ").append(budget.skippedSize).append(" skipped by size/budget, ")
                    .append(budget.skippedText).append(" skipped as unsupported/undecodable, ")
                    .append(budget.skippedError).append(" read/encoding errors");
            if (budget.truncated) output.append("; result or scan limit reached");
            if (budget.firstSkip != null) output.append("; example: ").append(truncate(budget.firstSkip, 240));
        }
        output.append(')');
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
            return failure("File exceeds 1 MiB native read/search limit; use another approved read method");
        }
        byte[] bytes = readUpTo(path, (int) MAX_FILE_BYTES);
        if (bytes.length > MAX_FILE_BYTES) {
            return failure("File grew beyond 1 MiB native read limit");
        }
        DecodedText decoded = decodeText(path, bytes, explicitResolver, hintResolver, true);
        if (decoded == null) {
            return failure("Not a supported text file: " + path);
        }
        String data = decoded.text();
        int startLine = boundedInt(args.get("startLine"), 1, 1, 1_000_000);
        int maxLines = boundedInt(args.get("maxLines"), 160, 1, 400);
        String[] lines = SvnCatText.lines(data);
        if (startLine > lines.length) {
            return success(path + ": requested startLine " + startLine + " exceeds " + lines.length + " lines");
        }
        StringBuilder output = new StringBuilder(path + " (" + lines.length + " lines, encoding: "
                + decoded.encoding() + "):\n");
        int startColumn = boundedInt(args.get("startColumn"), 1, 1, (int) MAX_FILE_BYTES);
        int index = startLine - 1;
        for (; index < lines.length && index < startLine - 1 + maxLines; index++) {
            String line = lines[index];
            int column = index == startLine - 1 ? startColumn : 1;
            if (column > line.codePointCount(0, line.length()) + 1) {
                return failure("Requested startColumn exceeds line " + (index + 1));
            }
            int offset = line.offsetByCodePoints(0, column - 1);
            String prefix = (index + 1) + (column == 1 ? "" : " [column " + column + "]") + ": ";
            int available = MAX_OUTPUT - 160 - output.length() - prefix.length() - 1;
            if (line.length() - offset > available) {
                if (index != startLine - 1) break;
                // A single long line cannot be recovered by advancing startLine.
                // Return a bounded fragment and point to its next Unicode character.
                int end = offset + available;
                if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
                output.append(prefix).append(line, offset, end).append('\n');
                int nextColumn = column + line.codePointCount(offset, end);
                output.append("... truncated; continue with startLine=").append(index + 1)
                        .append(", startColumn=").append(nextColumn);
                return success(output.toString());
            }
            output.append(prefix).append(line, offset, line.length()).append('\n');
        }
        if (index < lines.length) {
            output.append("... truncated; continue with startLine=").append(index + 1).append(", startColumn=1");
        }
        return success(output.toString());
    }

    /** Decoded file text plus the encoding that decoded it, reported to the model by read_file. */
    private record DecodedText(String text, String encoding) {
    }

    private static byte[] readUpTo(Path file, int limit) throws IOException {
        // Files.size() is only a snapshot; bound the actual read as well.
        try (InputStream input = Files.newInputStream(file)) {
            return input.readNBytes(limit + 1);
        }
    }

    private static DecodedText decodeText(Path file, byte[] bytes,
            java.util.function.BiFunction<Path, byte[], java.nio.charset.Charset> explicitResolver,
            java.util.function.Function<Path, java.nio.charset.Charset> hintResolver,
            boolean allowLossyRead) throws IOException {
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
        if (!allowLossyRead) return null;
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
        int searched;
        int skippedSize;
        int skippedText;
        int skippedError;
        String firstSkip;
        long bytes;
        boolean truncated;

        void note(String reason) {
            if (firstSkip == null) firstSkip = reason;
        }
    }
}
