package jp.updateit.editroom.mcchappy.core.svn;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Bounded line-based unified patch; never calls a configured external diff program. */
public final class SvnInternalDiff {
    private static final int CONTEXT = 3;
    private static final int MAX_LINES_PER_SIDE = 200_000;
    private static final int MAX_EDITS = 2000;
    private static final int MAX_COMPARISONS = 16_000_000;
    private record Edit(char marker, String line) { }

    private SvnInternalDiff() { }

    public static String unified(String path, String before, String after) throws SvnToolException {
        if (before.equals(after)) return "";
        List<String> oldLines = lines(before), newLines = lines(after);
        List<Edit> edits = editScript(oldLines, newLines);
        // Cumulative line counts supply correct positions, including empty ranges.
        int[] oldAt = new int[edits.size() + 1], newAt = new int[edits.size() + 1];
        for (int i = 0; i < edits.size(); i++) {
            char marker = edits.get(i).marker();
            oldAt[i + 1] = oldAt[i] + (marker == '+' ? 0 : 1);
            newAt[i + 1] = newAt[i] + (marker == '-' ? 0 : 1);
        }
        StringBuilder out = new StringBuilder("--- " + path + "\n+++ " + path + "\n");
        for (int i = 0; i < edits.size();) {
            if (edits.get(i).marker() == ' ') { i++; continue; }
            int start = Math.max(0, i - CONTEXT), last = i;
            // Merge changes sharing the same context; distant changes get their own hunk.
            for (i++; i < edits.size() && i <= last + CONTEXT * 2 + 1; i++) {
                if (edits.get(i).marker() != ' ') last = i;
            }
            int end = Math.min(edits.size(), last + CONTEXT + 1);
            int removed = oldAt[end] - oldAt[start], added = newAt[end] - newAt[start];
            out.append("@@ -").append(oldAt[start] + (removed == 0 ? 0 : 1)).append(',').append(removed)
                    .append(" +").append(newAt[start] + (added == 0 ? 0 : 1)).append(',').append(added).append(" @@\n");
            for (int j = start; j < end; j++) {
                Edit edit = edits.get(j);
                out.append(edit.marker()).append(edit.line());
                if (!edit.line().endsWith("\n")) out.append("\n\\ No newline at end of file\n");
                if (out.length() > SvnOutputLimiter.MAX_RAW_BYTES) throw limit();
            }
            i = end;
        }
        return out.toString();
    }

    private static List<String> lines(String text) throws SvnToolException {
        var lines = new ArrayList<String>();
        for (int at = 0; at < text.length();) {
            if (lines.size() == MAX_LINES_PER_SIDE) throw limit();
            int nl = text.indexOf('\n', at);
            int end = nl < 0 ? text.length() : nl + 1;
            // Retain the line ending so a missing final newline is a genuine change.
            lines.add(text.substring(at, end));
            at = end;
        }
        return lines;
    }

    /**
     * Myers shortest edit script with bounded distance, comparisons and trace memory.
     * A sparse edit to a large file can be linear in its size; highly dissimilar
     * inputs cannot cause unbounded quadratic allocation or comparisons.
     */
    private static List<Edit> editScript(List<String> oldLines, List<String> newLines) throws SvnToolException {
        int n = oldLines.size(), m = newLines.size(), bound = Math.min(n + m, MAX_EDITS);
        int offset = bound + 1;
        int[] frontier = new int[2 * bound + 3];
        var trace = new ArrayList<int[]>();
        int comparisons = 0;
        for (int d = 0; d <= bound; d++) {
            for (int k = -d; k <= d; k += 2) {
                int x = k == -d || k != d && frontier[offset + k - 1] < frontier[offset + k + 1]
                        ? frontier[offset + k + 1] : frontier[offset + k - 1] + 1;
                int y = x - k;
                while (x < n && y < m) {
                    if (++comparisons > MAX_COMPARISONS) return smallReplacement(oldLines, newLines);
                    if (!oldLines.get(x).equals(newLines.get(y))) break;
                    x++; y++;
                }
                frontier[offset + k] = x;
                if (x >= n && y >= m) return reconstruct(oldLines, newLines, trace);
            }
            trace.add(Arrays.copyOfRange(frontier, offset - d, offset + d + 1));
        }
        return smallReplacement(oldLines, newLines);
    }

    private static List<Edit> reconstruct(List<String> oldLines, List<String> newLines, List<int[]> trace) {
        int x = oldLines.size(), y = newLines.size();
        var edits = new ArrayList<Edit>();
        for (int d = trace.size(); d > 0; d--) {
            int k = x - y, offset = d - 1;
            int[] previous = trace.get(offset);
            int diagonal = k == -d || k != d && previous[offset + k - 1] < previous[offset + k + 1] ? k + 1 : k - 1;
            int px = previous[offset + diagonal], py = px - diagonal;
            while (x > px && y > py) {
                edits.add(new Edit(' ', oldLines.get(--x)));
                y--;
            }
            if (x == px) edits.add(new Edit('+', newLines.get(--y)));
            else edits.add(new Edit('-', oldLines.get(--x)));
        }
        while (x > 0 && y > 0) { edits.add(new Edit(' ', oldLines.get(--x))); y--; }
        Collections.reverse(edits);
        return edits;
    }

    /** Preserve complete replacement for small inputs supported by the previous implementation. */
    private static List<Edit> smallReplacement(List<String> oldLines, List<String> newLines) throws SvnToolException {
        if (oldLines.size() + newLines.size() > 4000) throw limit();
        var edits = new ArrayList<Edit>();
        oldLines.forEach(line -> edits.add(new Edit('-', line)));
        newLines.forEach(line -> edits.add(new Edit('+', line)));
        return edits;
    }

    private static SvnToolException limit() {
        return new SvnToolException("SVN diff exceeds the bounded comparison or patch limit; use SVN CLI");
    }
}
