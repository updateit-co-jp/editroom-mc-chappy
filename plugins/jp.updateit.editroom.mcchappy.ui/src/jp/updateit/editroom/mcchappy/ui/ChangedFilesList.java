package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import jp.updateit.editroom.mcchappy.ui.ChatTranscriptRenderer.ChangedFileAction;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.Rendered;
import jp.updateit.editroom.mcchappy.ui.PreferenceConstants.ChangedFilePath;

/** Match one explicit list in a completed answer against the turn's actual reviews.
 * Neither the Markdown label nor its link target can supply a comparison path. */
final class ChangedFilesList {
    private static final Pattern HEADER = Pattern.compile(
            "(?im)^ {0,3}(?:#{1,6} +)?(?:\\*\\*)?(?:Changed +Files|Updated *Files)(?: *\\((\\d{1,6})\\))?:?(?:\\*\\*)?:? *\\r?$");
    private static final Pattern ITEM = Pattern.compile(" {0,3}(?:[-*+]|[0-9]{1,3}[.)]) +(.+)");
    private static final Pattern POSITION = Pattern.compile("(?:#L\\d+(?:C\\d+)?|:\\d+(?::\\d+)?)$");

    private static final Pattern SUMMARY = Pattern.compile(
            "(?iu) *[-*+]?\\h*(?:[AMDR]\\h*[-—–:：]\\h*)?(?:上記\\h*|the +above +)?"
            + "(\\d{1,6})\\h*(?:ファイル|files?)(?:\\h*[(（][^\\r\\n)）]{1,100}[)）])?[。.]?\\h*");
    private static final Pattern NEXT_SECTION = Pattern.compile(
            "(?i) *(?:#{1,6} +|\\*\\*)?(?:Verification|Tests?|Risks?|Notes?|Status):?(?:\\*\\*)?:? *");

    record Entry(int offset, ChangedFileAction action, String detail) { }

    record Match(int from, int to, boolean fenced, List<Entry> entries) { }

    record ProjectPath(String name, String relative) { }

    record Row(ChangedFileAction action, String detail, String caption) {
        Row(ChangedFileAction action, String detail) { this(action, detail, ""); }
    }

    private record Caption(String project, List<String> components) {
        String last(int depth) {
            String suffix = String.join("/", components.subList(components.size() - depth, components.size()));
            return project.isEmpty() ? suffix : project + " / " + suffix;
        }
    }

    /** Labels only: references and the code-copy value are intentionally untouched. */
    static List<Row> captions(List<Row> rows, ChangedFilePath mode) {
        var captions = rows.stream().map(row -> caption(row.action(), mode)).toList();
        int[] widths = captions.stream().mapToInt(caption ->
                mode == ChangedFilePath.PROJECT_RELATIVE && !caption.project().isEmpty()
                        ? caption.components().size() : 1).toArray();
        var values = new ArrayList<String>(rows.size());
        var counts = new java.util.HashMap<String, Integer>();
        boolean expanded;
        do {
            values.clear();
            counts.clear();
            for (int i = 0; i < rows.size(); i++) {
                String value = captions.get(i).last(widths[i]);
                values.add(value);
                counts.merge(value, 1, Integer::sum);
            }
            expanded = false;
            for (int i = 0; i < rows.size(); i++) {
                Caption caption = captions.get(i);
                int depth = caption.components().size();
                if (counts.get(values.get(i)) > 1 && widths[i] < depth) {
                    // Only a verified Eclipse project supplies a full relative path.
                    // Otherwise keep the shortest distinguishing suffix, not an OS path.
                    widths[i] = caption.project().isEmpty() ? widths[i] + 1 : depth;
                    expanded = true;
                }
            }
        } while (expanded);
        var ordinals = new java.util.HashMap<String, Integer>();
        var used = new java.util.HashSet<>(values);
        var result = new ArrayList<Row>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            String value = values.get(i);
            if (counts.get(value) > 1) {
                String original = value;
                do value = original + " (" + ordinals.merge(original, 1, Integer::sum) + ")";
                while (!used.add(value));
            }
            result.add(new Row(rows.get(i).action(), rows.get(i).detail(), value));
        }
        return List.copyOf(result);
    }

    private static Caption caption(ChangedFileAction action, ChangedFilePath mode) {
        Path path = action.resolved();
        // Only the explicit opt-in uses the physical OS path, including for linked resources.
        // Never resolve model text or an unknown relative path against the IDE's working directory.
        if (mode == ChangedFilePath.ABSOLUTE && action.absolutePathKnown() && path != null && path.isAbsolute()) {
            return new Caption("", List.of(displayPath(path.toString())));
        }
        if (action.projectPath() != null) {
            var project = action.projectPath();
            return new Caption(displayPath(project.name()),
                    java.util.Arrays.stream(project.relative().split("/")).map(ChangedFilesList::displayPath).toList());
        }
        if (path != null && path.getNameCount() > 0) {
            // Ignore the machine root. When there is no known Eclipse project,
            // the basename is sufficient unless another row has the same name.
            var parts = new ArrayList<String>();
            path.forEach(part -> parts.add(displayPath(part.toString())));
            return new Caption("", parts);
        }
        return new Caption("", List.of(displayPath(action.label())));
    }

    record Box(int from, int to, boolean heading, List<Row> rows,
            String compareLabel, Runnable compare) {
        String text() {
            return rows.stream().map(row -> row.action().marker() + " " + displayPath(row.action().label()))
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
    }

    static String displayPath(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
    }

    /** Named fallback action for a partial WebView page and a styled SWT link. */
    record InlineButton(String context, Runnable delegate, boolean path, boolean codeSurface) implements Runnable {
        @Override public void run() { delegate.run(); }
    }

    private ChangedFilesList() { }

    static Match match(Rendered rendered, List<ChangedFileAction> actions) {
        String text = rendered.text();
        var heading = HEADER.matcher(text);
        if (!heading.find() || heading.group(1) != null && Integer.parseInt(heading.group(1)) != actions.size()) {
            return null;
        }
        int start = heading.start();
        int headingEnd = heading.end();
        int at = headingEnd + 1;
        if (heading.find() || inLiteral(rendered, start, headingEnd)) return null;
        while (at < text.length() && text.charAt(at) == '\n') at++;
        int from = at;
        ConversationMarkdown.CodeRange fence = null;
        for (var range : rendered.codeRanges()) {
            if (range.start() != from || !range.block()) continue;
            if (!range.closed() || !range.info().isEmpty() && !range.info().equalsIgnoreCase("text")) return null;
            fence = range;
            at = range.bodyStart();
            break;
        }
        int limit = fence == null ? text.length() : fence.start() + fence.length();
        Pattern itemPattern = fence == null ? ITEM : Pattern.compile("[AMDR] +(.+)");
        var rows = new ArrayList<Entry>();
        var remaining = new ArrayList<>(actions);
        while (at < limit) {
            int end = text.indexOf('\n', at);
            end = end < 0 ? limit : Math.min(end, limit);
            int tail = end > at && text.charAt(end - 1) == '\r' ? end - 1 : end;
            String line = text.substring(at, tail);
            int offset = at;
            at = end + 1;
            if (line.isBlank()) continue;
            var item = itemPattern.matcher(line);
            if (!item.matches()) {
                if (fence != null) return null;
                break;
            }
            if (remaining.isEmpty()) return null;
            String value = item.group(1).stripTrailing();
            int pathStart = offset + item.start(1);
            String target = null;
            for (var link : rendered.fileLinks()) {
                if (link.start() == pathStart) {
                    target = link.target();
                    break;
                }
            }
            ChangedFileAction selected = null;
            int pathLength = -1;
            for (var action : actions) {
                int length = matchLength(action, value, target);
                if (length >= 0) {
                    if (selected != null) return null;
                    selected = action;
                    pathLength = length;
                }
            }
            if (selected == null || !remaining.remove(selected)
                    || fence != null && (!selected.marker().equals(line.substring(0, 1))
                                    || pathLength != value.length())) return null;
            rows.add(new Entry(tail, selected, value.substring(pathLength)));
        }
        if (!remaining.isEmpty() || rows.isEmpty()) return null;
        int end = fence == null ? rows.getLast().offset() : limit;
        for (var range : rendered.codeRanges()) {
            if (range != fence && range.block() && range.start() < end && range.start() + range.length() > start) {
                return null;
            }
        }
        for (var table : rendered.tables()) {
            if (table.start() < end && table.end() > start) return null;
        }
        return new Match(from, end, fence != null, List.copyOf(rows));
    }

    /** Use model text only to locate a unique section, never to create an action. */
    static int summaryAnchor(Rendered view, int count) {
        String text = view.text();
        var headings = HEADER.matcher(text);
        int anchor = -1;
        while (headings.find()) {
            if (inLiteral(view, headings.start(), headings.end())) continue;
            if (anchor >= 0 || headings.group(1) != null && Integer.parseInt(headings.group(1)) != count) return -1;
            anchor = headings.end();
        }
        if (anchor < 0) return -1;
        for (int at = anchor + 1; at < text.length();) {
            int newline = text.indexOf('\n', at);
            int end = newline < 0 ? text.length() : newline;
            String line = text.substring(at, end).stripTrailing();
            if (!line.isBlank()) {
                if (inLiteral(view, at, end)) return -1;
                if (NEXT_SECTION.matcher(line).matches()) return anchor;
                var summary = SUMMARY.matcher(line);
                return summary.matches() && Integer.parseInt(summary.group(1)) == count ? end : -1;
            }
            at = end + 1;
        }
        return anchor;
    }

    private static boolean inLiteral(Rendered view, int from, int to) {
        return view.codeRanges().stream().anyMatch(r -> r.start() < to && r.start() + r.length() > from)
                || view.tables().stream().anyMatch(t -> t.start() < to && t.end() > from);
    }

    private static int matchLength(ChangedFileAction action, String value, String target) {
        Path path = action.resolved();
        if (path == null || !path.isAbsolute()) return -1;
        Path cwd = action.cwd();
        String absolute = path.toString().replace(java.io.File.separatorChar, '/');
        String relative = cwd != null && path.startsWith(cwd) ? cwd.relativize(path).toString()
                .replace(java.io.File.separatorChar, '/') : "";
        if (target != null) {
            // A basename is acceptable only as the caption of a verified link.
            try {
                Path destination = Path.of(POSITION.matcher(target).replaceFirst(""));
                if (!destination.isAbsolute()) {
                    if (cwd == null) return -1;
                    destination = cwd.resolve(destination);
                }
                if (!destination.normalize().equals(path)) return -1;
            } catch (InvalidPathException error) {
                return -1;
            }
            if (path.getFileName() != null && startsWith(value, path.getFileName().toString())) {
                return path.getFileName().toString().length();
            }
        }
        if (startsWith(value, absolute)) return absolute.length();
        if (!relative.isEmpty() && startsWith(value, relative)) return relative.length();
        if (!relative.isEmpty() && startsWith(value, "./" + relative)) return relative.length() + 2;
        return -1;
    }

    private static boolean startsWith(String value, String path) {
        if (!value.startsWith(path)) return false;
        String rest = value.substring(path.length());
        return rest.isEmpty() || rest.startsWith(": ") || rest.startsWith("：")
                || rest.startsWith(" - ") || rest.startsWith(" — ") || rest.startsWith(" – ");
    }
}
