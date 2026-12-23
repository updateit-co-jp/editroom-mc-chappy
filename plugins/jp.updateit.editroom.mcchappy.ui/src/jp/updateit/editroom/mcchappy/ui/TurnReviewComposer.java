package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Composes saved operation contents/hunks. It never reads today's workspace. */
final class TurnReviewComposer {
    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$");
    private static final int MAX_LINES = 200_000;
    private TurnReviewComposer() { }
    private static final class Line {
        final int original;
        String text;
        // An unrecorded line has null text/ending; payload CR stays inside text.
        String ending;
        Line(int original, String text, String ending) { this.original = original; this.text = text; this.ending = ending; }
    }
    private record TextLine(String text, String ending) { }
    private record Part(int start, List<TextLine> lines, boolean noNewline) { }

    static HistoricalFileReview compose(List<HistoricalFileReview> reviews) {
        if (reviews.isEmpty()) return HistoricalFileReview.unavailable("No saved changes for this turn.");
        if (reviews.size() == 1) return reviews.get(0);
        ArrayList<Line> original = new ArrayList<>(), current = new ArrayList<>();
        boolean completeLength = false, fullAnchor = false;
        long retainedChars = 0;
        try {
            for (HistoricalFileReview review : reviews) {
                if (review == null || !review.available()) return HistoricalFileReview.unavailable(
                        "At least one operation has no usable saved diff; a partial sequence cannot prove the turn result.");
                retainedChars += (long) review.before().length() + review.after().length();
                if (retainedChars > 4L * HistoricalFileReview.MAX_TEXT_CHARS) throw new IllegalArgumentException("Saved change sequence is too large.");
                if (review.fullContent()) {
                    List<TextLine> before = textLines(review.before()), after = textLines(review.after());
                    if (completeLength && current.size() != before.size()) throw new IllegalArgumentException("Saved operation sizes do not join.");
                    extend(current, original, before.size(), completeLength);
                    if (current.size() != before.size()) throw new IllegalArgumentException("Saved full contents do not match preceding hunks.");
                    verify(current, 0, before);
                    current.clear();
                    for (TextLine line : after) current.add(new Line(-1, line.text(), line.ending()));
                    completeLength = true;
                    fullAnchor = true;
                } else {
                    List<Part> before = parts(review.before(), true), after = parts(review.after(), false);
                    if (before.size() != after.size()) throw new IllegalArgumentException("Saved hunk sides differ.");
                    int offset = 0, previousEnd = 0;
                    for (int i = 0; i < before.size(); i++) {
                        Part old = before.get(i), replacement = after.get(i);
                        if (old.start() < previousEnd || Math.addExact(old.start(), offset) != replacement.start()) {
                            throw new IllegalArgumentException("Saved hunk positions do not agree.");
                        }
                        previousEnd = Math.addExact(old.start(), old.lines().size());
                        offset = Math.addExact(offset, replacement.lines().size() - old.lines().size());
                    }
                    // Apply bottom-up: all coordinates on the old side belong to the same operation.
                    for (int i = before.size() - 1; i >= 0; i--) {
                        Part old = before.get(i), replacement = after.get(i);
                        int end = Math.addExact(old.start(), old.lines().size());
                        extend(current, original, end, completeLength);
                        verify(current, old.start(), old.lines());
                        if (old.noNewline() || replacement.noNewline()) {
                            if (end != current.size()) throw new IllegalArgumentException("Saved end-of-file marker is not at the end.");
                            completeLength = true;
                        }
                        current.subList(old.start(), end).clear();
                        ArrayList<Line> inserted = new ArrayList<>();
                        for (TextLine line : replacement.lines()) inserted.add(new Line(-1, line.text(), line.ending()));
                        current.addAll(old.start(), inserted);
                        if (current.size() > MAX_LINES) throw new IllegalArgumentException("Saved hunks exceed the line limit.");
                    }
                }
                verifyEndings(current);
            }
            verifyEndings(original);
            boolean full = fullAnchor && completeLength && original.stream().allMatch(line -> line.text != null);
            String[] sparse = full ? null : renderSparse(original, current);
            String before = full ? render(original) : sparse[0];
            String after = full ? render(current) : sparse[1];
            if (before.length() > HistoricalFileReview.MAX_TEXT_CHARS || after.length() > HistoricalFileReview.MAX_TEXT_CHARS) {
                throw new IllegalArgumentException("Combined comparison exceeds the text limit.");
            }
            return new HistoricalFileReview(before, after, full, true, full
                    ? "Saved contents composed from the beginning to the end of this turn; no current workspace reads."
                    : "Combined recorded hunks. The @@ boundaries preserve their positions; unchanged ranges outside them were not recorded.");
        } catch (IllegalArgumentException | IndexOutOfBoundsException | ArithmeticException error) {
            return HistoricalFileReview.unavailable("Cannot safely combine this turn's saved changes: " + error.getMessage());
        }
    }

    private static void extend(List<Line> current, List<Line> original, int size, boolean complete) {
        if (size < 0 || size > MAX_LINES || (complete && size > current.size())) {
            throw new IllegalArgumentException("Invalid saved line range.");
        }
        while (current.size() < size) {
            Line line = new Line(original.size() + 1, null, null);
            original.add(line); current.add(line);
        }
    }

    private static void verify(List<Line> current, int start, List<TextLine> expected) {
        for (int i = 0; i < expected.size(); i++) {
            Line line = current.get(start + i);
            TextLine next = expected.get(i);
            if (line.text != null) {
                if (!line.text.equals(next.text()) || "".equals(line.ending) != "".equals(next.ending())
                        || (line.ending != null && next.ending() != null && !line.ending.equals(next.ending()))) {
                    throw new IllegalArgumentException("Saved operation contents or line endings do not join.");
                }
            }
            line.text = next.text();
            if (line.ending == null) line.ending = next.ending();
        }
    }

    private static void verifyEndings(List<Line> lines) {
        for (int i = 0; i + 1 < lines.size(); i++) {
            if ("".equals(lines.get(i).ending)) throw new IllegalArgumentException("Saved EOF line is followed by more contents.");
        }
    }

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

    private static List<String> lines(String text) {
        if (text.isEmpty()) return List.of();
        ArrayList<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        if (text.endsWith("\n")) lines.remove(lines.size() - 1);
        return lines;
    }

    private static List<Part> parts(String text, boolean oldSide) {
        List<String> lines = lines(text);
        ArrayList<Part> parts = new ArrayList<>();
        for (int i = 0; i < lines.size();) {
            if (lines.get(i).isEmpty()) { i++; continue; }
            Matcher header = HUNK.matcher(lines.get(i++));
            if (!header.matches()) throw new IllegalArgumentException("Missing saved hunk boundary.");
            int group = oldSide ? 1 : 3;
            int start = Integer.parseInt(header.group(group));
            int count = header.group(group + 1) == null ? 1 : Integer.parseInt(header.group(group + 1));
            int position = count == 0 ? start : start - 1;
            if (count < 0 || count > MAX_LINES || position < 0 || i + count > lines.size()) {
                throw new IllegalArgumentException("Invalid saved hunk count.");
            }
            ArrayList<TextLine> content = new ArrayList<>();
            for (int j = i; j < i + count; j++) content.add(new TextLine(lines.get(j), "\n"));
            i += count;
            boolean noNewline = i < lines.size() && "\\ No newline at end of file".equals(lines.get(i));
            if (noNewline) {
                if (count == 0) throw new IllegalArgumentException("An empty hunk has an EOF marker.");
                content.set(count - 1, new TextLine(content.get(count - 1).text(), ""));
                i++;
            }
            parts.add(new Part(position, List.copyOf(content), noNewline));
        }
        if (parts.isEmpty()) throw new IllegalArgumentException("No saved hunks.");
        for (int i = 0; i + 1 < parts.size(); i++) {
            if (parts.get(i).noNewline()) throw new IllegalArgumentException("Saved hunks continue after an EOF marker.");
        }
        return parts;
    }

    /** Sparse results retain coordinates so they can be composed again across turns. */
    private static String[] renderSparse(List<Line> original, List<Line> current) {
        StringBuilder before = new StringBuilder(), after = new StringBuilder();
        int oldStart = 0, newStart = 0;
        for (int oldIndex = 0; oldIndex < original.size(); oldIndex++) {
            Line unknown = original.get(oldIndex);
            if (unknown.text != null) continue;
            // An unrecorded original line can only be unchanged: deleting or replacing
            // it would have supplied its old text in an operation's hunk.
            int newIndex = newStart;
            while (newIndex < current.size() && current.get(newIndex).original != unknown.original) newIndex++;
            if (newIndex == current.size()) throw new IllegalArgumentException("An unrecorded range was changed without saved contents.");
            appendRange(before, after, original, oldStart, oldIndex, current, newStart, newIndex);
            oldStart = oldIndex + 1;
            newStart = newIndex + 1;
        }
        appendRange(before, after, original, oldStart, original.size(), current, newStart, current.size());
        return new String[] { before.toString(), after.toString() };
    }

    private static void appendRange(StringBuilder before, StringBuilder after,
            List<Line> original, int oldStart, int oldEnd, List<Line> current, int newStart, int newEnd) {
        int oldCount = oldEnd - oldStart, newCount = newEnd - newStart;
        if (oldCount == 0 && newCount == 0) return;
        if (!before.isEmpty()) { before.append('\n'); after.append('\n'); }
        String header = "@@ -" + (oldCount == 0 ? oldStart : oldStart + 1) + "," + oldCount
                + " +" + (newCount == 0 ? newStart : newStart + 1) + "," + newCount + " @@\n";
        before.append(header); after.append(header);
        appendLines(before, original, oldStart, oldEnd);
        appendLines(after, current, newStart, newEnd);
    }

    private static void appendLines(StringBuilder result, List<Line> lines, int start, int end) {
        for (int i = start; i < end; i++) {
            Line line = lines.get(i);
            result.append(line.text).append('\n');
            if ("".equals(line.ending)) result.append("\\ No newline at end of file\n");
        }
    }

    static boolean composable(HistoricalFileReview review) {
        if (review == null || !review.available()) return false;
        if (review.fullContent() || review.before().equals(review.after())) return true;
        try { parts(review.before(), true); parts(review.after(), false); return true; }
        catch (RuntimeException invalid) { return false; }
    }

    private static String render(List<Line> lines) {
        StringBuilder result = new StringBuilder();
        for (Line line : lines) result.append(line.text).append(line.ending);
        return result.toString();
    }
}
