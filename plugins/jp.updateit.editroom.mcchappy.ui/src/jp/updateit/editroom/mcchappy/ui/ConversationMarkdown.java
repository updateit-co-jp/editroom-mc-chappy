package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Markdown projection used by the SWT conversation renderer. */
final class ConversationMarkdown {
    static final String TABLE_SEPARATOR = "\t│ ";
    private static final Pattern TABLE_DELIMITER = Pattern.compile(":?-+:?");
    static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");
    private static final Pattern BLOCK_START = Pattern.compile(
            "^(?: {0,3}\t| {4}| {0,3}(?:`{3,}|~{3,}|>|#{1,6}(?: |$)|(?:[-+*]|\\d{1,9}[.)]) +))");
    private static final Pattern RAW_FILE_REFERENCE = Pattern.compile(
            "(?<![\\p{Alnum}_])((?:(?:[A-Za-z]:[\\\\/]|/|\\.{1,2}[\\\\/])[^\\s<>\\\"'`]+|"
                    + "(?:[\\p{Alnum}_.@()-]+[\\\\/])+[\\p{Alnum}_.@()-]+\\.[A-Za-z0-9]{1,16})"
                    + "(?::\\d+(?::\\d+)?)?(?:#L\\d+(?:C\\d+)?)?)");

    private ConversationMarkdown() {
    }

    static Rendered render(String source) {
        return render(source, false);
    }

    static Rendered render(String source, boolean showTables) {
        return renderWindow(source, showTables, -1, false);
    }

    static Rendered renderWindow(String source, boolean showTables, int continuedLine, boolean partialTail) {
        if (source == null || source.isEmpty()) {
            return new Rendered("", List.of(), List.of(), List.of());
        }
        StringBuilder output = new StringBuilder();
        ArrayList<CodeRange> ranges = new ArrayList<>();
        ArrayList<FileLink> links = new ArrayList<>();
        ArrayList<Table> tables = new ArrayList<>();
        String fence = null;
        String fenceInfo = "";
        int codeStart = -1;
        int index = 0;
        while (index < source.length()) {
            int lineEnd = lineEnd(source, index);
            boolean hasNewline = lineEnd < source.length();
            String line = source.substring(index, lineEnd);
            Matcher marker = FENCE.matcher(line.stripTrailing());
            // A page edge is not a Markdown line break: a line's suffix
            // cannot open or close a fence or become a new table header.
            boolean originalLineStart = index != continuedLine;
            if (originalLineStart && (hasNewline || !partialTail) && marker.matches()) {
                String run = marker.group(1);
                String info = marker.group(2).strip();
                if (fence == null) {
                    fence = run;
                    fenceInfo = info;
                    codeStart = output.length();
                    if (!info.isEmpty()) {
                        output.append(info).append('\n');
                    }
                    index = lineEnd + 1;
                    continue;
                }
                if (run.startsWith(fence) && info.isEmpty()) {
                    ranges.add(new CodeRange(codeStart, output.length() - codeStart,
                            true, fenceInfo, true));
                    fence = null;
                    index = lineEnd + 1;
                    continue;
                }
            }
            if (fence != null) {
                appendPlainText(line, output, links);
            } else {
                if (showTables && originalLineStart && hasNewline) {
                    int next = appendTable(source, line, lineEnd + 1, output, ranges, links, tables);
                    if (next != lineEnd + 1) {
                        index = next;
                        continue;
                    }
                }
                appendInline(line, output, ranges, links);
            }
            if (hasNewline) output.append('\n');
            index = lineEnd + 1;
        }
        if (fence != null) {
            ranges.add(new CodeRange(codeStart, output.length() - codeStart, true, fenceInfo, false));
        }
        return new Rendered(output.toString(), ranges, links, tables);
    }

    private static int lineEnd(String source, int start) {
        int newline = source.indexOf('\n', start);
        return newline < 0 ? source.length() : newline;
    }

    private static int appendTable(String source, String header, int delimiterStart, StringBuilder output,
            List<CodeRange> ranges, List<FileLink> links, List<Table> tables) {
        int delimiterEnd = lineEnd(source, delimiterStart);
        List<String> headings = tableHeader(header, source.substring(delimiterStart, delimiterEnd));
        if (headings.isEmpty()) return delimiterStart;

        int start = output.length();
        List<List<Cell>> rows = new ArrayList<>();
        rows.add(appendTableRow(headings, output, ranges, links));
        int next = Math.min(delimiterEnd + 1, source.length());
        while (next < source.length()) {
            int end = lineEnd(source, next);
            String line = source.substring(next, end);
            List<String> cells = tableRow(line, headings.size());
            if (cells.isEmpty()) break;
            rows.add(appendTableRow(cells, output, ranges, links));
            next = Math.min(end + 1, source.length());
        }
        tables.add(new Table(start, output.length(), List.copyOf(rows)));
        return next;
    }

    static List<String> tableHeader(String header, String delimiter) {
        if (header.isBlank() || startsBlock(header)
                || (!hasCellSeparator(header) && !hasCellSeparator(delimiter))) return List.of();
        List<String> headings = tableCells(header);
        List<String> delimiters = tableCells(delimiter);
        return headings.size() == delimiters.size()
                && delimiters.stream().allMatch(cell -> TABLE_DELIMITER.matcher(cell).matches())
                ? headings : List.of();
    }

    static List<String> tableRow(String line, int columns) {
        if (!hasCellSeparator(line) || startsBlock(line)) return List.of();
        List<String> cells = tableCells(line);
        return cells.size() > columns ? List.of() : cells;
    }

    static String cellText(String cell) {
        StringBuilder text = new StringBuilder();
        appendInline(cell, text, new ArrayList<>(), new ArrayList<>());
        return text.toString();
    }

    private static boolean startsBlock(String line) {
        return BLOCK_START.matcher(line).find();
    }

    private static boolean hasCellSeparator(String line) {
        return findUnescaped(line, '|', 0) >= 0;
    }

    private static List<String> tableCells(String line) {
        String value = line.strip();
        List<String> cells = new ArrayList<>();
        int start = value.startsWith("|") ? 1 : 0;
        int pipe = findUnescaped(value, '|', start);
        while (pipe >= 0) {
            cells.add(tableCell(value.substring(start, pipe)));
            start = pipe + 1;
            pipe = findUnescaped(value, '|', start);
        }
        if (start < value.length()) cells.add(tableCell(value.substring(start)));
        return cells;
    }

    /** Preserve the column positions when a bounded preview starts inside a table row.
     * Empty placeholders represent cells that are wholly on the preceding page. */
    static String partialTableRowPrefix(String line, int cut, int columns) {
        int start = 0;
        while (start < cut && Character.isWhitespace(line.charAt(start))) start++;
        if (start < cut && line.charAt(start) == '|') start++;
        int skipped = 0;
        for (int pipe = findUnescaped(line, '|', start); pipe >= 0 && pipe < cut;
                pipe = findUnescaped(line, '|', pipe + 1)) {
            skipped++;
        }
        if (skipped == 0 || skipped >= columns) return "";

        // If the page break bisects an escape before a pipe, keep its original
        // delimiter meaning. The whole TSV callback always reads the raw row.
        int previous = cut;
        while (previous > 0 && line.charAt(previous - 1) == '\\') previous--;
        int next = cut;
        while (next < line.length() && line.charAt(next) == '\\') next++;
        String escape = ((cut - previous) & 1) != 0 && next < line.length() && line.charAt(next) == '|'
                ? "\\" : "";
        return "|" + " |".repeat(skipped) + escape;
    }

    private static String tableCell(String source) {
        // Table delimiters are recognized before inline Markdown, even inside a code span.
        return source.strip().replace("\\|", "|").replace('\t', ' ');
    }

    private static List<Cell> appendTableRow(List<String> cells, StringBuilder output,
            List<CodeRange> ranges, List<FileLink> links) {
        List<Cell> spans = new ArrayList<>(cells.size());
        for (String cell : cells) {
            if (!spans.isEmpty()) output.append(TABLE_SEPARATOR);
            int start = output.length();
            appendInline(cell, output, ranges, links);
            spans.add(new Cell(start, output.length() - start));
        }
        output.append('\n');
        return List.copyOf(spans);
    }

    private static void appendInline(String line, StringBuilder output, List<CodeRange> ranges,
            List<FileLink> links) {
        int cursor = 0;
        while (cursor < line.length()) {
            int codeOpen = line.indexOf('`', cursor);
            int linkOpen = line.indexOf('[', cursor);
            int next = earliest(codeOpen, linkOpen);
            if (next < 0) {
                appendPlainText(line.substring(cursor), output, links);
                return;
            }
            appendPlainText(line.substring(cursor, next), output, links);
            if (next == codeOpen) {
                int contentStart = backtickRunEnd(line, codeOpen);
                int delimiterLength = contentStart - codeOpen;
                int close = findCodeSpanEnd(line, contentStart, delimiterLength);
                if (close < 0) {
                    appendPlainText(line.substring(codeOpen, contentStart), output, links);
                    cursor = contentStart;
                    continue;
                }
                String codeText = line.substring(contentStart, close);
                if (codeText.startsWith(" ") && codeText.endsWith(" ")
                        && codeText.chars().anyMatch(character -> character != ' ')) {
                    codeText = codeText.substring(1, codeText.length() - 1);
                }
                int codeStart = output.length();
                appendPlainText(codeText, output, links);
                ranges.add(new CodeRange(codeStart, output.length() - codeStart, false));
                cursor = close + delimiterLength;
                continue;
            }

            MarkdownLink markdownLink = parseMarkdownLink(line, linkOpen);
            if (markdownLink == null) {
                output.append(line.charAt(linkOpen));
                cursor = linkOpen + 1;
                continue;
            }
            if (!isFileTarget(markdownLink.target())) {
                output.append(line, linkOpen, markdownLink.end());
                cursor = markdownLink.end();
                continue;
            }
            int linkStart = output.length();
            output.append(markdownLink.label());
            links.add(new FileLink(linkStart, markdownLink.label().length(),
                    markdownLink.label(), markdownLink.target()));
            cursor = markdownLink.end();
        }
    }

    private static int findCodeSpanEnd(String line, int start, int delimiterLength) {
        int candidate = line.indexOf('`', start);
        while (candidate >= 0) {
            int end = backtickRunEnd(line, candidate);
            if (end - candidate == delimiterLength) return candidate;
            candidate = line.indexOf('`', end);
        }
        return -1;
    }

    private static int backtickRunEnd(String line, int start) {
        int end = start + 1;
        while (end < line.length() && line.charAt(end) == '`') end++;
        return end;
    }

    private static MarkdownLink parseMarkdownLink(String line, int open) {
        int labelEnd = findUnescaped(line, ']', open + 1);
        if (labelEnd < 0 || labelEnd + 1 >= line.length() || line.charAt(labelEnd + 1) != '(') {
            return null;
        }
        int targetStart = labelEnd + 2;
        int targetEnd = findClosingParenthesis(line, targetStart);
        if (targetEnd < 0) {
            return null;
        }
        String label = line.substring(open + 1, labelEnd);
        String target = line.substring(targetStart, targetEnd).trim();
        if (label.isEmpty() || target.isEmpty()) {
            return null;
        }
        if (target.startsWith("<") && target.endsWith(">") && target.length() > 2) {
            target = target.substring(1, target.length() - 1).trim();
        }
        return new MarkdownLink(label, target, targetEnd + 1);
    }

    private static int findUnescaped(String value, char needle, int start) {
        boolean escaped = false;
        for (int index = start; index < value.length(); index++) {
            char current = value.charAt(index);
            if (!escaped && current == needle) {
                return index;
            }
            if (!escaped && current == '\\') {
                escaped = true;
            } else {
                escaped = false;
            }
        }
        return -1;
    }

    private static int findClosingParenthesis(String value, int start) {
        boolean escaped = false;
        int depth = 0;
        for (int index = start; index < value.length(); index++) {
            char current = value.charAt(index);
            if (!escaped && current == '(') {
                depth++;
            } else if (!escaped && current == ')') {
                if (depth == 0) {
                    return index;
                }
                depth--;
            }
            if (!escaped && current == '\\') {
                escaped = true;
            } else {
                escaped = false;
            }
        }
        return -1;
    }

    /** Keep an ordinary file reference whole when a WebView page must cut a long line. */
    static int fileReferenceEdge(String source, int cut, boolean forward) {
        if (cut <= 0 || cut >= source.length() || referenceBoundary(source.charAt(cut - 1))
                || referenceBoundary(source.charAt(cut))) return cut;
        // Inspect only the token around a forced break, not the preceding line or response.
        int lookaround = 512;
        int lower = Math.max(0, cut - lookaround);
        int upper = cut + Math.min(lookaround, source.length() - cut);
        int from = cut;
        int to = cut;
        boolean separator = false;
        while (from > lower && !referenceBoundary(source.charAt(from - 1))) {
            char ch = source.charAt(--from);
            separator |= ch == '/' || ch == '\\';
        }
        while (to < upper && !referenceBoundary(source.charAt(to))) {
            char ch = source.charAt(to++);
            separator |= ch == '/' || ch == '\\';
        }
        if (!separator || (from == lower && from > 0 && !referenceBoundary(source.charAt(from - 1)))
                || (to == upper && to < source.length() && !referenceBoundary(source.charAt(to)))) return cut;
        String word = source.substring(from, to);
        var references = new ArrayList<FileLink>(1);
        appendPlainText(word, new StringBuilder(word.length()), references);
        for (FileLink ref : references) {
            int start = from + ref.start();
            int end = start + ref.length();
            if (start < cut && cut < end) return forward ? start : end;
        }
        return cut;
    }

    private static boolean referenceBoundary(char c) {
        return Character.isWhitespace(c) || "<>\"'`".indexOf(c) >= 0;
    }

    private static final Pattern FULLWIDTH_PATH_START =
            Pattern.compile("（(?:[A-Za-z]:[\\\\/]|/|\\.{1,2}[\\\\/])");

    /** Delimit only paired prose parentheses, preserving the source's UTF-16 offsets. */
    private static CharSequence delimitFullwidthPaths(String value) {
        if (value.indexOf('（') < 0) return value;
        Matcher opening = FULLWIDTH_PATH_START.matcher(value);
        StringBuilder delimited = null;
        int from = 0;
        while (opening.find(from)) {
            int depth = 1;
            from = opening.end();
            while (from < value.length()) {
                char ch = value.charAt(from++);
                if (Character.isWhitespace(ch)) break;
                if (ch == '（') depth++;
                if (ch == '）' && --depth == 0) {
                    if (delimited == null) delimited = new StringBuilder(value);
                    delimited.setCharAt(from - 1, ' ');
                    break;
                }
            }
        }
        return delimited == null ? value : delimited;
    }

    private static void appendPlainText(String value, StringBuilder output, List<FileLink> links) {
        if (value == null || value.isEmpty()) {
            return;
        }
        int outputStart = output.length();
        output.append(value);
        // Every raw reference contains a separator. Markdown links (including
        // file:README) are parsed separately, before this plain-text step.
        if (!hasPathSeparator(value)) return;
        Matcher matcher = RAW_FILE_REFERENCE.matcher(delimitFullwidthPaths(value));
        while (matcher.find()) {
            int relativeStart = matcher.start(1);
            int relativeEnd = relativeStart + trimTrailingPunctuation(matcher.group(1)).length();
            if (relativeEnd == relativeStart || hasWebUriPrefix(value, relativeStart)) {
                continue;
            }
            int[] unwrapped = unwrapReference(value, relativeStart, relativeEnd);
            relativeStart = unwrapped[0];
            String candidate = value.substring(relativeStart, unwrapped[1]);
            if (!isFileTarget(candidate)) {
                continue;
            }
            int length = candidate.length();
            // Text is appended in order. find() returns disjoint matches,
            // and trimming can only narrow them; earlier links end before this one.
            links.add(new FileLink(outputStart + relativeStart, length, candidate, candidate));
        }
    }

    /**
     * A raw match can include one or both prose parentheses around the path.
     * Strip only balanced outer pairs and retain parentheses within names.
     */
    private static int[] unwrapReference(String text, int start, int end) {
        int left = start;
        int right = end;
        while (left > 0 && text.charAt(left - 1) == '(') left--;
        while (right < text.length() && text.charAt(right) == ')') right++;

        int bodyStart = left;
        while (bodyStart < right && text.charAt(bodyStart) == '(') bodyStart++;
        int bodyEnd = right;
        while (bodyEnd > bodyStart && text.charAt(bodyEnd - 1) == ')') bodyEnd--;
        if (bodyStart == left || bodyEnd == right) return new int[] { start, end };

        int depth = bodyStart - left;
        int wrapping = depth;
        for (int at = bodyStart; at < bodyEnd; at++) {
            char c = text.charAt(at);
            if (c == '(') depth++;
            if (c == ')') depth--;
            wrapping = Math.min(wrapping, depth);
        }
        if (wrapping <= 0 || depth != right - bodyEnd) return new int[] { start, end };
        return new int[] { Math.max(start, left + wrapping), Math.min(end, right - wrapping) };
    }

    private static boolean hasWebUriPrefix(String value, int matchStart) {
        int prefixStart = Math.max(0, matchStart - 8);
        String prefix = value.substring(prefixStart, matchStart).toLowerCase(Locale.ROOT);
        return prefix.endsWith("http:") || prefix.endsWith("https:") || prefix.endsWith("ftp:");
    }

    private static String trimTrailingPunctuation(String value) {
        int end = value.length();
        while (end > 0) {
            char current = value.charAt(end - 1);
            if (current == '.' || current == ',' || current == ';' || current == ':'
                    || current == '!' || current == '?' || current == ']' || current == '}') {
                end--;
                continue;
            }
            break;
        }
        return value.substring(0, end);
    }

    private static boolean isFileTarget(String target) {
        String normalized = target == null ? "" : target.strip();
        if (normalized.isEmpty()) {
            return false;
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("ftp://") || lower.startsWith("mailto:")) {
            return false;
        }
        if (lower.startsWith("file:")) {
            return true;
        }
        // A :line:column or #LlineCcolumn suffix contains no separator,
        // so removing it first cannot change the result, even on Windows.
        return hasPathSeparator(normalized);
    }

    private static boolean hasPathSeparator(String value) {
        return value.indexOf('/') >= 0 || value.indexOf('\\') >= 0;
    }

    private static int earliest(int first, int second) {
        if (first < 0) {
            return second;
        }
        if (second < 0) {
            return first;
        }
        return Math.min(first, second);
    }

    // Preserve the SWT range (which includes the info string) while exposing
    // the exact body boundary and fence state to semantic renderers.
    record CodeRange(int start, int length, boolean block, String info, boolean closed) {
        CodeRange(int start, int length, boolean block) {
            this(start, length, block, "", true);
        }

        int bodyStart() {
            return start + (info.isEmpty() ? 0 : info.length() + 1);
        }
    }

    record FileLink(int start, int length, String label, String target) {
        FileLink {
            label = label == null ? "" : label;
            target = target == null ? "" : target;
        }
    }

    record Cell(int start, int length) {
    }

    record Table(int start, int end, List<List<Cell>> rows) {
    }

    record Rendered(String text, List<CodeRange> codeRanges, List<FileLink> fileLinks, List<Table> tables) {
        Rendered {
            text = text == null ? "" : text;
            codeRanges = codeRanges == null ? List.of() : List.copyOf(codeRanges);
            fileLinks = fileLinks == null ? List.of() : List.copyOf(fileLinks);
            tables = List.copyOf(tables);
        }
    }

    private record MarkdownLink(String label, String target, int end) {
    }
}
