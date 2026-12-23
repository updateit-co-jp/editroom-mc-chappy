package jp.updateit.editroom.mcchappy.core;

/** Regression checks for reconstructing the before side of completed Codex file changes. */
public final class UnifiedDiffReviewTestMain {
    private UnifiedDiffReviewTestMain() {
    }

    public static void main(String[] args) {
        updateRoundTrip();
        addedFileRoundTrip();
        deletedFileRoundTrip();
        System.out.println("UNIFIED DIFF REVIEW TEST PASSED");
    }

    private static void updateRoundTrip() {
        String before = "alpha\nbeta\ngamma\n";
        String diff = "--- a/sample.txt\n+++ b/sample.txt\n"
                + "@@ -1,3 +1,4 @@\n"
                + " alpha\n-beta\n+Beta\n+inserted\n gamma\n";
        String after = UnifiedDiffApplier.apply(before, diff);
        assertEquals("alpha\nBeta\ninserted\ngamma\n", after, "update apply");
        assertEquals(before, UnifiedDiffApplier.reverseApply(after, diff), "update reverse");
    }

    private static void addedFileRoundTrip() {
        String diff = "--- /dev/null\n+++ b/new.txt\n"
                + "@@ -0,0 +1,2 @@\n+one\n+two\n";
        String after = UnifiedDiffApplier.apply("", diff);
        assertEquals("one\ntwo\n", after, "add apply");
        assertEquals("", UnifiedDiffApplier.reverseApply(after, diff), "add reverse");
    }

    private static void deletedFileRoundTrip() {
        String before = "old\ncontent";
        String diff = "--- a/old.txt\n+++ /dev/null\n"
                + "@@ -1,2 +0,0 @@\n-old\n-content\n\\ No newline at end of file\n";
        String after = UnifiedDiffApplier.apply(before, diff);
        assertEquals("", after, "delete apply");
        assertEquals(before, UnifiedDiffApplier.reverseApply(after, diff), "delete reverse");
    }

    private static void assertEquals(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + " expected <" + escaped(expected) + "> but was <" + escaped(actual) + ">");
        }
    }

    private static String escaped(String value) {
        return value.replace("\r", "\\r").replace("\n", "\\n");
    }
}
