package jp.updateit.editroom.mcchappy.core.svn;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import jp.updateit.editroom.mcchappy.core.UnifiedDiffApplier;

/** Sparse, distant, repeated and pathological edits, with forward/reverse patch validation. */
public final class SvnInternalDiffTestMain {
    public static void main(String[] args) throws Exception {
        List<String> base = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) base.add("line " + i + "\n");
        List<String> changed = new ArrayList<>(base);
        changed.set(10_000, "edited\n");
        String before = String.join("", base), after = String.join("", changed);
        String patch = roundTrip(before, after);
        require(patch.lines().count() == 11 && patch.contains("@@ -9998,7 +9998,7 @@")
                && patch.contains("-line 10000\n+edited\n"), "sparse large diff: " + patch);
        changed.addFirst("first\n"); changed.remove(10); changed.add("last");
        patch = roundTrip(before, String.join("", changed));
        require(patch.lines().filter(s -> s.startsWith("@@ ")).count() == 4, "distant changes require separate hunks");
        roundTrip("", "one"); roundTrip("one", ""); roundTrip("one", "one\n"); roundTrip("one\n", "one");
        roundTrip("a\na\nb\na\n", "b\na\na\nb\n");
        roundTrip("a\n\n\n", "a\n\n");
        require(SvnInternalDiff.unified("file", before, before).isEmpty(), "equal text");
        Random random = new Random(271);
        for (int trial = 0; trial < 500; trial++) roundTrip(randomText(random), randomText(random));
        expectLimit("a\n".repeat(200_001), "b\n");
        expectLimit("a\n".repeat(4000), "b\n".repeat(4000));
        System.out.println("PASS bounded unified diff: 20,000 lines, 4 hunks, EOF, empty files, repeated lines, 500 random round trips, limits");
    }
    private static String randomText(Random random) {
        StringBuilder text = new StringBuilder();
        int n = random.nextInt(30);
        for (int i = 0; i < n; i++) text.append((char) ('a' + random.nextInt(5))).append(i + 1 < n || random.nextBoolean() ? "\n" : "");
        return text.toString();
    }
    private static String roundTrip(String oldText, String newText) throws Exception {
        String patch = SvnInternalDiff.unified("file", oldText, newText);
        if (oldText.equals(newText)) { require(patch.isEmpty(), "equal text"); return patch; }
        require(newText.equals(UnifiedDiffApplier.apply(oldText, patch)), "forward failed: " + patch);
        require(oldText.equals(UnifiedDiffApplier.reverseApply(newText, patch)), "reverse failed: " + patch);
        return patch;
    }
    private static void expectLimit(String before, String after) throws Exception {
        try { SvnInternalDiff.unified("file", before, after); throw new AssertionError("limit not enforced"); }
        catch (SvnToolException expected) { require(expected.getMessage().contains("use SVN CLI"), "clear limit diagnostic"); }
    }
    private static void require(boolean value, String error) { if (!value) throw new AssertionError(error); }
}
