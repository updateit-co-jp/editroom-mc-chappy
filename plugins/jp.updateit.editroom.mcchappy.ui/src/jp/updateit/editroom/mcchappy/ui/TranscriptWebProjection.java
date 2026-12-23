package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.Cell;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.CodeRange;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.FileLink;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.Rendered;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.Table;

/** Projects a completed message. Source Markdown, file targets and callbacks stay in Java. */
final class TranscriptWebProjection {
    private static final int MAX_TABLE_CELLS = 512;
    private final Rendered view;
    private final Function<FileLink, String> register;
    private final Function<String, String> copy;
    private final boolean continuedFence;
    private int nextCode;
    private int nextLink;

    private TranscriptWebProjection(Rendered view, Function<FileLink, String> register,
            Function<String, String> copy, boolean continuedFence) {
        this.continuedFence = continuedFence;
        this.view = view;
        this.register = register;
        this.copy = copy;
    }

    static List<Map<String, Object>> project(String markdown, boolean showTables,
            Function<FileLink, String> register, Function<String, String> copy) {
        return new TranscriptWebProjection(ConversationMarkdown.render(markdown, showTables),
                register, copy, false).blocks();
    }

    // Replace only a proven matching display range; never change the Markdown
    // or its copy callbacks. A range of length zero adds a block at the anchor.
    static List<Map<String, Object>> projectWithFiles(String source, Function<FileLink, String> register,
            Function<String, String> copy, ChangedFilesList.Box box, Map<String, Object> renderedFiles) {
        var projection = new TranscriptWebProjection(ConversationMarkdown.render(source, true), register, copy, false);
        return projection.fileBlocks(box, renderedFiles);
    }

    private record Section(int start, int end, Object contents) { }

    private List<Map<String, Object>> fileBlocks(ChangedFilesList.Box box, Map<String, Object> renderedFiles) {
        int start = box.from() < 0 ? view.text().length() : box.from();
        int end = box.to() < 0 ? start : box.to();
        var sections = new ArrayList<Section>();
        for (CodeRange range : view.codeRanges()) {
            if (range.block() && (range.start() < start || range.start() + range.length() > end)) {
                sections.add(new Section(range.start(), range.start() + range.length(), range));
            }
        }
        for (Table table : view.tables()) sections.add(new Section(table.start(), table.end(), table));
        sections.add(new Section(start, end, renderedFiles));
        // A zero-width insertion at the start of another block goes first.
        sections.sort(java.util.Comparator.comparingInt(Section::start).thenComparingInt(Section::end));
        var result = new ArrayList<Map<String, Object>>();
        int from = 0;
        for (Section section : sections) {
            text(result, from, section.start());
            if (section.contents() instanceof CodeRange range) result.add(codeBlock(range));
            else if (section.contents() instanceof Table table) result.add(tableBlock(table));
            else {
                if (box.heading()) result.add(Map.of("kind", "text",
                        "parts", List.of(UiMessages.text("view.changes.compactTitle"))));
                result.add(renderedFiles);
            }
            from = section.end();
        }
        text(result, from, view.text().length());
        return List.copyOf(result);
    }

    /** Windows refer to the original UTF-16 source. A cut inside a block repeats
     * only its opening line(s), never its earlier contents. Whole-block copy is lazy. */
    static List<Map<String, Object>> project(String source, boolean tables,
            Function<FileLink, String> register, Function<Supplier<String>, String> copy,
            int start, int end) {
        if (start == 0 && end == source.length()) {
            return project(source, tables, register, value -> copy.apply(() -> value));
        }
        Context first = contextAt(source, tables, start, false);
        Context tail = contextAt(source, tables, end, true);
        // If the delimiter is on the next page, the visible header is still
        // plain text. Do not give its copy callback to an unrelated earlier block.
        Context last = tail != null && tail.body <= end ? tail : null;
        String prefix = first == null ? "" : source.substring(first.start, Math.min(first.body, start));
        int continuedLine = start > 0 && source.charAt(start - 1) != '\n' ? prefix.length() : -1;
        boolean partialTail = end < source.length() && source.charAt(end) != '\n';
        String partialRow = partialTableRowPrefix(source, first, start);
        Rendered view = ConversationMarkdown.renderWindow(prefix + partialRow + source.substring(start, end),
                tables, continuedLine, partialTail);
        long blocks = view.tables().size() + view.codeRanges().stream().filter(CodeRange::block).count();
        int[] count = {0};
        return new TranscriptWebProjection(view, register, fragment -> {
            int number = ++count[0];
            Context context = number == 1 && first != null ? first : number == blocks ? last : null;
            return copy.apply(context == null ? () -> fragment : () -> context.fullText(source));
        }, first != null && first.fence != null).blocks();
    }

    private static String partialTableRowPrefix(String source, Context first, int start) {
        if (first == null || first.fence != null || start <= first.body || source.charAt(start - 1) == '\n') return "";
        int lower = Math.max(first.body, start - 12_000);
        int line = start - 1;
        while (line >= lower && source.charAt(line) != '\n') line--;
        if (line < lower && lower != first.body) return "";
        int rowStart = line + 1;
        int rowEnd = structuralEnd(source, rowStart, source.length());
        // Keep the existing limit for overlong lines and do not put trailing
        // non-table text under a heading simply because it starts mid-line.
        if (rowEnd < start) return "";
        String rawRow = source.substring(rowStart, rowEnd);
        return first.continues(rawRow)
                ? ConversationMarkdown.partialTableRowPrefix(rawRow, start - rowStart, first.columns)
                : "";
    }

    private record Context(int start, int body, String fence, int columns) {
        boolean continues(String line) {
            if (fence == null) return !ConversationMarkdown.tableRow(line, columns).isEmpty();
            var marker = ConversationMarkdown.FENCE.matcher(line.stripTrailing());
            return !(marker.matches() && marker.group(1).startsWith(fence) && marker.group(2).isBlank());
        }

        String fullText(String source) {
            int at = body;
            if (fence != null) {
                while (at < source.length()) {
                    int end = lineEnd(source, at);
                    if (!continues(source.substring(at, end))) break;
                    at = Math.min(end + 1, source.length());
                }
                return source.substring(body, at);
            }
            // Convert one row at a time: even a very long table never builds
            // a whole-message Rendered tree just to copy it.
            int split = lineEnd(source, start);
            var header = ConversationMarkdown.tableHeader(source.substring(start, split),
                    source.substring(split + 1, lineEnd(source, split + 1)));
            var output = new StringBuilder();
            boolean pad = (long) columns * rowsUpToLimit(source) <= MAX_TABLE_CELLS;
            appendTsv(output, header, pad);
            while (at < source.length()) {
                int end = lineEnd(source, at);
                var row = ConversationMarkdown.tableRow(source.substring(at, end), columns);
                if (row.isEmpty()) break;
                appendTsv(output.append('\n'), row, pad);
                at = end + 1;
            }
            return output.toString();
        }

        private int rowsUpToLimit(String source) {
            int rows = 1;
            int at = body;
            while (at < source.length() && (long) columns * rows <= MAX_TABLE_CELLS) {
                int end = lineEnd(source, at);
                if (!continues(source.substring(at, end))) break;
                rows++;
                at = end + 1;
            }
            return rows;
        }

        private void appendTsv(StringBuilder output, List<String> cells, boolean pad) {
            for (int i = 0; i < cells.size(); i++) {
                if (i > 0) output.append('\t');
                output.append(ConversationMarkdown.cellText(cells.get(i)));
            }
            if (pad) output.append("\t".repeat(columns - cells.size()));
        }
    }

    private static int lineEnd(String source, int at) {
        int end = source.indexOf('\n', at);
        return end < 0 ? source.length() : end;
    }

    private static int structuralEnd(String source, int start, int until) {
        int bound = start + Math.min(12_001, until - start);
        int newline = source.indexOf('\n', start, bound);
        return newline >= 0 ? newline : bound == source.length() ? bound : -1;
    }

    private static Context tableContext(String source, int start, int delimiter, String header) {
        if (delimiter >= source.length()) return null;
        int end = structuralEnd(source, delimiter, source.length());
        if (end < 0) return null;
        int columns = ConversationMarkdown.tableHeader(header, source.substring(delimiter, end)).size();
        return columns == 0 ? null : new Context(start, Math.min(end + 1, source.length()), null, columns);
    }

    // One bounded cursor, not a process-wide cache of conversation bodies.
    // Sequential pages scan only newly traversed lines. Backward jumps rebuild
    // the cursor, never a Markdown tree or link/action list for the hidden text.
    private static WeakReference<String> previous = new WeakReference<>(null);
    private static int position;
    private static Context current;
    private static boolean showTables;
    private static boolean insideLongLine;

    private static synchronized Context contextAt(String source, boolean tables, int until, boolean forCopy) {
        if (previous.get() != source || showTables != tables || position > until) {
            previous = new WeakReference<>(source);
            showTables = tables;
            position = 0;
            current = null;
            insideLongLine = false;
        }
        while (position < until) {
            int end = structuralEnd(source, position, until);
            if (insideLongLine || end < 0) {
                if (!insideLongLine && until - position <= 12_000) {
                    // A first slice can end within a genuine header. Confirm
                    // its original beginning and delimiter before repeating it;
                    // a bare suffix is never enough evidence of a new table.
                    if (current == null && tables) {
                        int endOfLine = structuralEnd(source, position, source.length());
                        if (endOfLine >= 0 && endOfLine < source.length()) {
                            return tableContext(source, position, endOfLine + 1, source.substring(position, endOfLine));
                        }
                    }
                    break;
                }
                // Overlong lines are text, not structural headers. Advance in
                // bounded windows even for a multi-megabyte single line.
                int newline = source.indexOf('\n', position, until);
                insideLongLine = newline < 0;
                if (current != null && current.fence == null) current = null;
                position = insideLongLine ? until : newline + 1;
                continue;
            }
            String line = source.substring(position, end);
            int next = Math.min(end + 1, source.length());
            if (current != null && current.fence != null) {
                if (!current.continues(line)) current = null;
            } else if (current == null || !current.continues(line)) {
                current = null;
                var marker = ConversationMarkdown.FENCE.matcher(line.stripTrailing());
                if (marker.matches()) {
                    current = new Context(position, next, marker.group(1), 0);
                } else if (tables) {
                    current = tableContext(source, position, next, line);
                    if (current != null) next = current.body;
                }
            }
            position = next;
        }
        if (current != null && current.fence == null && position == until && until < source.length()) {
            int end = structuralEnd(source, until, source.length());
            // An overlong next line is not a display continuation we can
            // inspect within this budget. But a copy can defer the full line's
            // validation until the user clicks, instead of copying the header
            // or previous rows from the current window only.
            if (end < 0) return forCopy ? current : null;
            if (!current.continues(source.substring(until, end))) return null;
        }
        return current;
    }

    private List<Map<String, Object>> blocks() {
        List<Map<String, Object>> result = new ArrayList<>();
        int from = 0;
        int tableIndex = 0;
        for (CodeRange range : view.codeRanges()) {
            if (!range.block()) continue;
            while (tableIndex < view.tables().size() && view.tables().get(tableIndex).start() < range.start()) {
                Table table = view.tables().get(tableIndex++);
                text(result, from, table.start());
                result.add(tableBlock(table));
                from = table.end();
            }
            text(result, from, range.start());
            int end = range.start() + range.length();
            result.add(codeBlock(range));
            from = end;
        }
        for (; tableIndex < view.tables().size(); tableIndex++) {
            Table table = view.tables().get(tableIndex);
            text(result, from, table.start());
            result.add(tableBlock(table));
            from = table.end();
        }
        text(result, from, view.text().length());
        return List.copyOf(result);
    }

    private Map<String, Object> codeBlock(CodeRange range) {
        int end = range.start() + range.length();
        String body = view.text().substring(range.bodyStart(), end);
        boolean complete = range.closed() && !(continuedFence && range.start() == 0);
        return Map.of("kind", "code", "info", range.info(), "closed", complete,
                "parts", parts(range.bodyStart(), end), "copy", copy.apply(body));
    }

    private void text(List<Map<String, Object>> output, int start, int end) {
        if (end > start) output.add(Map.of("kind", "text", "parts", parts(start, end)));
    }

    private Map<String, Object> tableBlock(Table table) {
        int columns = table.rows().getFirst().size();
        boolean compact = (long) columns * table.rows().size() > MAX_TABLE_CELLS;
        StringBuilder tsv = new StringBuilder();
        List<List<List<Object>>> rows = new ArrayList<>();
        for (List<Cell> row : table.rows()) {
            List<List<Object>> cells = new ArrayList<>();
            int count = compact ? row.size() : columns;
            for (int i = 0; i < count; i++) {
                if (i != 0) tsv.append('\t');
                if (i < row.size()) {
                    Cell cell = row.get(i);
                    int end = cell.start() + cell.length();
                    tsv.append(view.text(), cell.start(), end);
                    if (!compact) cells.add(parts(cell.start(), end));
                } else {
                    cells.add(List.of());
                }
            }
            tsv.append('\n');
            if (!compact) rows.add(cells);
        }
        String value = tsv.substring(0, tsv.length() - 1);
        String id = copy.apply(value);
        // Use a flat projection for wide/sparse tables; never allocate a giant rectangular
        // grid of missing cells. Retain actionable file references just as in ordinary rows.
        return compact ? Map.of("kind", "table", "parts", parts(table.start(), table.end()), "copy", id)
                : Map.of("kind", "table", "rows", rows, "copy", id);
    }

    // Both range lists are sorted, non-overlapping within each list. Walk each
    // once, including links nested inside inline code, table cells and fences.
    private List<Object> parts(int start, int end) {
        List<Object> result = new ArrayList<>();
        int pos = start;
        while (pos < end) {
            while (nextCode < view.codeRanges().size()) {
                CodeRange range = view.codeRanges().get(nextCode);
                if (!range.block() && range.start() + range.length() > pos) break;
                nextCode++;
            }
            while (nextLink < view.fileLinks().size()) {
                FileLink link = view.fileLinks().get(nextLink);
                if (link.start() + link.length() > pos) break;
                nextLink++;
            }
            int stop = end;
            boolean inline = false;
            if (nextCode < view.codeRanges().size()) {
                CodeRange range = view.codeRanges().get(nextCode);
                inline = range.start() <= pos;
                stop = Math.min(stop, inline ? range.start() + range.length() : range.start());
            }
            String action = null;
            if (nextLink < view.fileLinks().size()) {
                FileLink link = view.fileLinks().get(nextLink);
                if (link.start() == pos && link.start() + link.length() <= stop) {
                    stop = pos + link.length();
                    action = register.apply(link);
                } else if (link.start() > pos) {
                    stop = Math.min(stop, link.start());
                }
            }
            String content = view.text().substring(pos, stop);
            if (action != null && !action.isBlank()) {
                result.add(Map.of("text", content, "inline", inline, "link", action));
            } else if (inline) {
                result.add(Map.of("text", content, "inline", true));
            } else {
                result.add(content);
            }
            pos = stop;
        }
        return result;
    }

    /** Single offline document. Only the exact scripts and styles in the bundle may run. */
    static String shell() {
        return shell(false);
    }

    static String shell(boolean gtk) {
        String document = resource("transcript.html");
        // SWT 4.36 WebKitGTK implements BrowserFunction via a synchronous
        // XMLHttpRequest to a WebKit-registered, in-process URI handler.
        // Permit only that handler, never a network scheme or navigation.
        if (gtk) document = document.replace("connect-src 'none';", "connect-src swt://browserfunction/;");
        String script = resource("transcript.js");
        String style = resource("transcript.css");
        return document.replace("@SCRIPT_HASH@", digest(script))
                .replace("@STYLE_HASH@", digest(style))
                .replace("@STYLE@", style).replace("@SCRIPT@", script);
    }

    private static String resource(String name) {
        try (InputStream input = TranscriptWebProjection.class.getResourceAsStream("/webview/" + name)) {
            if (input == null) throw new IllegalStateException("Missing transcript asset " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read transcript asset " + name, e);
        }
    }

    private static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
