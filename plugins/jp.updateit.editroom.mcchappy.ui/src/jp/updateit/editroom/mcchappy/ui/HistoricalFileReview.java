package jp.updateit.editroom.mcchappy.ui;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Immutable contents from ONE edit operation, never reconstructed from today's workspace. */
record HistoricalFileReview(String before, String after, boolean fullContent, boolean available, String note) {
    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$");
    static final int MAX_TEXT_CHARS = 2 * 1024 * 1024;

    static HistoricalFileReview recordedContent(String kind, String content) {
        if (content == null) return unavailable("The saved operation has no file contents.");
        if (content.length() > MAX_TEXT_CHARS || content.indexOf('\0') >= 0) {
            return unavailable("The saved contents are binary or exceed the 2,097,152-character text limit.");
        }
        if ("add".equals(kind)) return new HistoricalFileReview("", content, true, true, "Saved added-file contents.");
        if ("delete".equals(kind)) return new HistoricalFileReview(content, "", true, true, "Saved deleted-file contents.");
        return recorded(content);
    }

    static HistoricalFileReview unavailable(String reason) {
        return new HistoricalFileReview("", "", false, false, reason);
    }

    /**
     * A saved unified diff proves the changed lines, but not the rest of the historical file.
     * Compare only recorded hunks, explicitly marking their boundaries on BOTH sides.
     */
    static HistoricalFileReview recorded(String diff) {
        if (diff == null || diff.isEmpty()) return unavailable("The saved operation has no text diff.");
        if (diff.length() > MAX_TEXT_CHARS) return unavailable("The saved diff exceeds the 2,097,152-character text limit.");
        if (diff.indexOf('\0') >= 0) return unavailable("Binary contents cannot be compared as text.");
        String[] lines = normalizeFraming(diff).split("\n", -1);
        StringBuilder before = new StringBuilder(), after = new StringBuilder();
        long oldRemaining = 0, newRemaining = 0;
        long previousOldEnd = 0, previousNewEnd = 0;
        boolean inHunk = false, found = false;
        char previousMarker = 0;
        try {
            for (int index = 0; index < lines.length; index++) {
                String line = lines[index];
                Matcher hunk = HUNK.matcher(line);
                if (hunk.matches()) {
                    if (oldRemaining != 0 || newRemaining != 0) return unavailable("The saved diff is truncated.");
                    long oldStart = Long.parseLong(hunk.group(1));
                    long newStart = Long.parseLong(hunk.group(3));
                    oldRemaining = hunk.group(2) == null ? 1 : Long.parseLong(hunk.group(2));
                    newRemaining = hunk.group(4) == null ? 1 : Long.parseLong(hunk.group(4));
                    long oldIndex = oldRemaining == 0 ? oldStart : oldStart - 1;
                    long newIndex = newRemaining == 0 ? newStart : newStart - 1;
                    if (oldIndex < previousOldEnd || newIndex < previousNewEnd
                            || oldRemaining > MAX_TEXT_CHARS || newRemaining > MAX_TEXT_CHARS) {
                        return unavailable("The saved diff contains invalid or overlapping hunk ranges.");
                    }
                    previousOldEnd = oldIndex + oldRemaining;
                    previousNewEnd = newIndex + newRemaining;
                    if (found) { before.append('\n'); after.append('\n'); }
                    // Equal boundary labels do not introduce fictitious source changes.
                    before.append(line).append('\n');
                    after.append(line).append('\n');
                    found = true;
                    inHunk = true;
                    previousMarker = 0;
                    continue;
                }
                if (inHunk && "\\ No newline at end of file".equals(line)) {
                    if (previousMarker == 0) return unavailable("Misplaced end-of-file marker in saved diff.");
                    if (previousMarker != '+') before.append(line).append('\n');
                    if (previousMarker != '-') after.append(line).append('\n');
                    previousMarker = 0;
                    continue;
                }
                if (oldRemaining == 0 && newRemaining == 0) {
                    // Header-like changed text INSIDE a hunk is handled below, not discarded.
                    if (line.isEmpty() || line.startsWith("diff --git ") || line.startsWith("index ")
                            || line.startsWith("--- ") || line.startsWith("+++ ")
                            || line.startsWith("new file mode ") || line.startsWith("deleted file mode ")
                            || line.startsWith("old mode ") || line.startsWith("new mode ")
                            || line.startsWith("rename from ") || line.startsWith("rename to ")
                            || line.startsWith("similarity index ") || line.startsWith("dissimilarity index ")) continue;
                    return unavailable("The saved diff contains unsupported data outside a hunk.");
                }
                if (!inHunk || line.isEmpty()) return unavailable("The saved diff contains an invalid hunk line.");
                previousMarker = line.charAt(0);
                String content = line.substring(1);
                switch (previousMarker) {
                case ' ' -> { oldRemaining--; newRemaining--; before.append(content).append('\n'); after.append(content).append('\n'); }
                case '-' -> { oldRemaining--; before.append(content).append('\n'); }
                case '+' -> { newRemaining--; after.append(content).append('\n'); }
                default -> { return unavailable("The saved diff contains an unsupported hunk line."); }
                }
                if (oldRemaining < 0 || newRemaining < 0) return unavailable("The saved diff hunk counts do not match.");
            }
        } catch (NumberFormatException error) {
            return unavailable("The saved diff has an invalid line range.");
        }
        if (!found || oldRemaining != 0 || newRemaining != 0) return unavailable("The saved diff is missing or truncated.");
        return new HistoricalFileReview(before.toString(), after.toString(), false, true,
                "Recorded hunks only. Unchanged lines outside these hunks were not saved; this is not the current file.");
    }

    /** Normalize CRLF patch framing only; a payload CR in an LF-framed diff is source content. */
    private static String normalizeFraming(String diff) {
        for (String line : diff.split("\n", -1)) {
            if (line.endsWith("\r") && HUNK.matcher(line.substring(0, line.length() - 1)).matches()) {
                return diff.replace("\r\n", "\n");
            }
            if (HUNK.matcher(line).matches()) return diff;
        }
        return diff;
    }
}
