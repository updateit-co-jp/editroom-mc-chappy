package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Applies a single-file unified diff to text for read-only compare previews. */
public final class UnifiedDiffApplier {
    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$");
    private static final String NO_NEWLINE = "\\ No newline at end of file";
    private record TextLine(String text, String ending) { }
    private record PatchLine(char marker, String text, boolean noNewline) { }
    private record Hunk(int oldStart, int oldCount, int newStart, int newCount, List<PatchLine> lines) { }

    private UnifiedDiffApplier() { }

    public static String apply(String original, String unifiedDiff) {
        return apply(original, unifiedDiff, false);
    }

    /** Reconstructs the pre-change text from saved revised text and its original unified diff. */
    public static String reverseApply(String revised, String unifiedDiff) {
        return apply(revised, unifiedDiff, true);
    }

    private static String apply(String text, String unifiedDiff, boolean reverse) {
        List<TextLine> source = textLines(text == null ? "" : text);
        ArrayList<TextLine> output = new ArrayList<>();
        int sourceIndex = 0;
        for (Hunk hunk : hunks(unifiedDiff == null ? "" : unifiedDiff)) {
            int oldCount = reverse ? hunk.newCount() : hunk.oldCount();
            int newCount = reverse ? hunk.oldCount() : hunk.newCount();
            int oldStart = reverse ? hunk.newStart() : hunk.oldStart();
            int newStart = reverse ? hunk.oldStart() : hunk.newStart();
            // An empty range is located AFTER oldStart lines, including insertion at EOF.
            int target = position(oldStart, oldCount), revisedTarget = position(newStart, newCount);
            if (target < sourceIndex || target > source.size() || oldCount > source.size() - target) {
                throw new IllegalArgumentException("Unified diff has an invalid or overlapping source range");
            }
            while (sourceIndex < target) output.add(source.get(sourceIndex++));
            if (output.size() != revisedTarget) {
                throw new IllegalArgumentException("Unified diff old/new positions do not agree");
            }
            for (PatchLine patch : hunk.lines()) {
                char marker = reverse ? reverseMarker(patch.marker()) : patch.marker();
                switch (marker) {
                case ' ' -> {
                    verifySource(source, sourceIndex, patch);
                    output.add(source.get(sourceIndex++));
                }
                case '-' -> {
                    verifySource(source, sourceIndex, patch);
                    sourceIndex++;
                }
                case '+' -> output.add(new TextLine(patch.text(), patch.noNewline() ? "" : "\n"));
                default -> throw new IllegalArgumentException("Invalid unified diff marker");
                }
            }
        }
        while (sourceIndex < source.size()) output.add(source.get(sourceIndex++));
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < output.size(); i++) {
            TextLine line = output.get(i);
            if (line.ending().isEmpty() && i + 1 != output.size()) {
                throw new IllegalArgumentException("Unified diff places an end-of-file marker before the last line");
            }
            result.append(line.text()).append(line.ending());
        }
        return result.toString();
    }

    private static List<Hunk> hunks(String diff) {
        String[] lines = normalizeFraming(diff).split("\n", -1);
        ArrayList<Hunk> hunks = new ArrayList<>();
        for (int index = 0; index < lines.length;) {
            String line = lines[index++];
            Matcher header = HUNK.matcher(line);
            if (!header.matches()) {
                if (!hunks.isEmpty() && (line.startsWith("diff --git ") || line.startsWith("--- ") || line.startsWith("+++ "))) {
                    throw new IllegalArgumentException("Expected a single-file unified diff");
                }
                if (line.isEmpty() || metadata(line)) continue;
                throw new IllegalArgumentException("Malformed data outside a unified diff hunk");
            }
            int oldStart = Integer.parseInt(header.group(1)), newStart = Integer.parseInt(header.group(3));
            int oldCount = count(header.group(2)), newCount = count(header.group(4));
            position(oldStart, oldCount); position(newStart, newCount);
            int oldRemaining = oldCount, newRemaining = newCount;
            ArrayList<PatchLine> body = new ArrayList<>();
            while (oldRemaining != 0 || newRemaining != 0
                    || (index < lines.length && NO_NEWLINE.equals(lines[index]))) {
                if (index >= lines.length) throw new IllegalArgumentException("Truncated unified diff hunk");
                String entry = lines[index++];
                if (NO_NEWLINE.equals(entry)) {
                    if (body.isEmpty()) throw new IllegalArgumentException("Misplaced end-of-file marker");
                    PatchLine previous = body.get(body.size() - 1);
                    if (previous.noNewline() || (previous.marker() != '+' && oldRemaining != 0)
                            || (previous.marker() != '-' && newRemaining != 0)) {
                        throw new IllegalArgumentException("Misplaced end-of-file marker");
                    }
                    body.set(body.size() - 1, new PatchLine(previous.marker(), previous.text(), true));
                    continue;
                }
                if (entry.isEmpty()) throw new IllegalArgumentException("Truncated unified diff hunk");
                char marker = entry.charAt(0);
                switch (marker) {
                case ' ' -> { oldRemaining--; newRemaining--; }
                case '-' -> oldRemaining--;
                case '+' -> newRemaining--;
                default -> throw new IllegalArgumentException("Invalid unified diff hunk line");
                }
                if (oldRemaining < 0 || newRemaining < 0) throw new IllegalArgumentException("Unified diff hunk counts do not match");
                // Header-looking source text is still content until the declared counts are consumed.
                body.add(new PatchLine(marker, entry.substring(1), false));
            }
            hunks.add(new Hunk(oldStart, oldCount, newStart, newCount, List.copyOf(body)));
        }
        if (hunks.isEmpty()) throw new IllegalArgumentException("Unified diff contains no hunks");
        return hunks;
    }

    private static int count(String value) { return value == null ? 1 : Integer.parseInt(value); }

    /** A CR in a GNU/git hunk body belongs to the file, not to the patch framing. */
    private static String normalizeFraming(String diff) {
        for (String line : diff.split("\n", -1)) {
            if (line.endsWith("\r") && HUNK.matcher(line.substring(0, line.length() - 1)).matches()) {
                return diff.replace("\r\n", "\n");
            }
            if (HUNK.matcher(line).matches()) return diff;
        }
        return diff;
    }

    private static int position(int start, int count) {
        if (start < 0 || count < 0 || (count != 0 && start == 0)) {
            throw new IllegalArgumentException("Invalid unified diff line range");
        }
        return count == 0 ? start : start - 1;
    }

    private static boolean metadata(String line) {
        return line.startsWith("diff --git ") || line.startsWith("index ") || line.startsWith("--- ") || line.startsWith("+++ ")
                || line.startsWith("new file mode ") || line.startsWith("deleted file mode ")
                || line.startsWith("old mode ") || line.startsWith("new mode ")
                || line.startsWith("rename from ") || line.startsWith("rename to ")
                || line.startsWith("similarity index ") || line.startsWith("dissimilarity index ");
    }

    private static char reverseMarker(char marker) { return marker == '+' ? '-' : marker == '-' ? '+' : marker; }

    private static void verifySource(List<TextLine> source, int index, PatchLine expected) {
        if (index >= source.size()) throw new IllegalArgumentException("Unified diff exceeds source length at line " + (index + 1));
        TextLine actual = source.get(index);
        if (!actual.text().equals(expected.text()) || actual.ending().isEmpty() != expected.noNewline()) {
            throw new IllegalArgumentException("Unified diff context or newline mismatch at line " + (index + 1));
        }
    }

    /** Split only the LF framing; payload CR is retained, including literal CR before EOF. */
    private static List<TextLine> textLines(String text) {
        ArrayList<TextLine> lines = new ArrayList<>();
        int start = 0, next;
        while ((next = text.indexOf('\n', start)) >= 0) {
            lines.add(new TextLine(text.substring(start, next), "\n"));
            start = next + 1;
        }
        if (start < text.length()) lines.add(new TextLine(text.substring(start), ""));
        return lines;
    }
}
