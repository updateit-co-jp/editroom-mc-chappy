package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;

import jp.updateit.editroom.mcchappy.core.UnifiedDiffApplier;

/** Executable comparison-content regressions found in the v0.15.1 follow-up audit. */
public final class DiffContentAuditTestMain {
    private static final String EOF = "\\ No newline at end of file\n";
    private static final List<String> failures = new ArrayList<>();
    private DiffContentAuditTestMain() { }

    public static void main(String[] args) {
        check("zero-count insertion positions", DiffContentAuditTestMain::insertionRanges);
        check("whole-file deletion is empty", DiffContentAuditTestMain::wholeDeletion);
        check("header-looking hunk payload", DiffContentAuditTestMain::headerPayload);
        check("EOF additions/removals round-trip", DiffContentAuditTestMain::eofRoundTrips);
        check("multiple hunks keep both coordinates", DiffContentAuditTestMain::multipleHunks);
        check("malformed hunks cannot produce partial results", DiffContentAuditTestMain::invalidHunks);
        check("full snapshots preserve each side's LF/CRLF", DiffContentAuditTestMain::fullLineEndings);
        check("incompatible full newline chain is rejected", DiffContentAuditTestMain::incompatibleFullEndings);
        check("sparse original/final EOF survives nested composition", DiffContentAuditTestMain::sparseEndings);
        check("mixed full/hunk chain preserves original EOF", DiffContentAuditTestMain::mixedSnapshots);
        check("incompatible hunk coordinates are rejected", DiffContentAuditTestMain::invalidComposition);
        check("rename metadata does not hide saved content hunks", DiffContentAuditTestMain::renameMetadata);
        check("raw CR payload and LF/CRLF conversion stay exact", DiffContentAuditTestMain::rawDiffLineEndings);
        if (!failures.isEmpty()) throw new AssertionError(failures.size() + " comparison regressions: " + String.join("; ", failures));
        System.out.println("DIFF CONTENT AUDIT: 13 SCENARIOS PASSED");
    }

    private static void insertionRanges() {
        roundTrip("a\nb\nc\n", "@@ -3,0 +4 @@\n+d\n", "a\nb\nc\nd\n");
        roundTrip("a\nb\nc\n", "@@ -1,0 +2 @@\n+x\n", "a\nx\nb\nc\n");
        roundTrip("a\nb\nc\n", "@@ -0,0 +1 @@\n+x\n", "x\na\nb\nc\n");
    }

    private static void wholeDeletion() {
        roundTrip("a\n", "@@ -1 +0,0 @@\n-a\n", "");
        roundTrip("a\nb\n", "@@ -1,2 +0,0 @@\n-a\n-b\n", "");
        roundTrip("a", "@@ -1 +0,0 @@\n-a\n" + EOF, "");
    }

    private static void headerPayload() {
        roundTrip("-- old\n", "--- a/example.txt\n+++ b/example.txt\n@@ -1 +1 @@\n--- old\n+++ new\n", "++ new\n");
        roundTrip("--- old\n+++ old\n", "@@ -1,2 +1,2 @@\n---- old\n-+++ old\n+--- new\n++++ new\n", "--- new\n+++ new\n");
    }

    private static void eofRoundTrips() {
        roundTrip("", "@@ -0,0 +1,2 @@\n+one\n+two\n", "one\ntwo\n");
        roundTrip("", "@@ -0,0 +1 @@\n+one\n" + EOF, "one");
        roundTrip("a", "@@ -1 +1 @@\n-a\n" + EOF + "+b\n", "b\n");
        roundTrip("a\n", "@@ -1 +1 @@\n-a\n+b\n" + EOF, "b");
        roundTrip("a", "@@ -1 +1 @@\n-a\n" + EOF + "+b\n" + EOF, "b");
        roundTrip("a\r\nb\r\nc\n", "@@ -2 +2 @@\n-b\r\n+B\r\n", "a\r\nB\r\nc\n");
    }

    private static void multipleHunks() {
        roundTrip("a\nb\nc\nd\ne\n", "@@ -1 +1,2 @@\n-a\n+A\n+AA\n@@ -4,0 +6 @@\n+X\n", "A\nAA\nb\nc\nd\nX\ne\n");
        roundTrip("a\nb\nc\nd\ne\n", "@@ -2 +1,0 @@\n-b\n@@ -4 +3 @@\n-d\n+D\n", "a\nc\nD\ne\n");
    }

    private static void invalidHunks() {
        reject("a\n", "@@ -1,2 +1,2 @@\n-a\n+b\n", "truncated counts");
        reject("a\nb\n", "@@ -1 +2 @@\n-a\n+A\n", "inconsistent new coordinate");
        reject("a\n", "@@ -8,0 +9 @@\n+x\n", "insertion beyond EOF");
        reject("a\nb\n", "@@ -1 +1 @@\n-a\n+A\n@@ -1 +1 @@\n-a\n+B\n", "overlapping hunks");
        reject("a\nb\n", "@@ -1 +1 @@\n-a\n+A\n" + EOF, "EOF before unchanged tail");
        reject("a\n", "@@ -1 +1 @@\n-a\n+A\n+extra\n", "extra body beyond counts");
    }

    private static void fullLineEndings() {
        HistoricalFileReview joined = compose(full("a\r\n", "b\n"), full("b\n", "c\n"));
        equal("a\r\n", joined.before(), "original CRLF"); equal("c\n", joined.after(), "final LF");
        require(joined.fullContent(), "saved full contents stay full");
        joined = compose(full("a\n", "b\r\n"), full("b\r\n", "c\r\n"));
        equal("a\n", joined.before(), "original LF"); equal("c\r\n", joined.after(), "final CRLF");
        joined = compose(full("a\r\nb\nc", "A\nB\r\nC\n"), full("A\nB\r\nC\n", "final\r\ntail"));
        equal("a\r\nb\nc", joined.before(), "mixed original separators"); equal("final\r\ntail", joined.after(), "mixed final separators");
    }

    private static void incompatibleFullEndings() {
        require(!TurnReviewComposer.compose(List.of(full("a\n", "b\r\n"), full("b\n", "c\n"))).available(),
                "different full middle contents must not join just because logical lines match");
        require(!TurnReviewComposer.compose(List.of(full("a\n", "b"), full("b\n", "c\n"))).available(),
                "a missing middle final newline cannot be silently changed");
    }

    private static void sparseEndings() {
        HistoricalFileReview first = compose(patch("@@ -1 +1 @@\n-a\n" + EOF + "+b\n"), patch("@@ -1 +1 @@\n-b\n+c\n"));
        require(first.before().contains(EOF) && !first.after().contains(EOF), "original EOF metadata survives");
        HistoricalFileReview joined = compose(first, patch("@@ -1 +1 @@\n-c\n+d\n" + EOF));
        require(joined.before().contains(EOF) && joined.after().contains(EOF), "both final EOF boundaries survive another turn");
        require(joined.before().contains("a\n") && joined.after().contains("d\n"), "nested composition keeps endpoints");
        require(!TurnReviewComposer.compose(List.of(patch("@@ -1 +1 @@\n-a\n+b\n" + EOF), patch("@@ -1 +1 @@\n-b\n+c\n"))).available(),
                "sparse chain must match missing final newline");
    }

    private static void mixedSnapshots() {
        HistoricalFileReview joined = compose(full("a", "b\n"), patch("@@ -1 +1 @@\n-b\n+c\n"));
        equal("a", joined.before(), "full original EOF"); equal("c\n", joined.after(), "patched final newline");
        joined = compose(patch("@@ -1 +1 @@\n-a\n" + EOF + "+b\n"), full("b\n", "c\n"));
        equal("a", joined.before(), "sparse original EOF before full snapshot"); equal("c\n", joined.after(), "full final newline");
        joined = compose(patch("@@ -1 +1 @@\n-a\n+b\n" + EOF), full("b", "c\n"));
        equal("a\n", joined.before(), "original newline before no-EOF intermediate"); equal("c\n", joined.after(), "final newline after no-EOF intermediate");
        joined = compose(full("a\r\n", "b\r\n"), patch("@@ -1 +1 @@\n-b\r\n+c\r\n"));
        equal("a\r\n", joined.before(), "original full CRLF"); equal("c\r\n", joined.after(), "unchanged CRLF convention after hunk");
    }

    private static void invalidComposition() {
        require(!TurnReviewComposer.compose(List.of(patch("@@ -1 +1 @@\n-a\n+b\n"), patch("@@ -1 +7 @@\n-b\n+c\n"))).available(),
                "recorded inconsistent new coordinates cannot be ignored");
        require(!TurnReviewComposer.compose(List.of(full("a\nb\n", "A\nb\n"), patch("@@ -1 +1 @@\n-A\n+AA\n" + EOF))).available(),
                "recorded EOF must not discard a known trailing line");
    }

    private static void renameMetadata() {
        HistoricalFileReview renamed = patch("diff --git a/old.txt b/new.txt\nsimilarity index 75%\n"
                + "rename from old.txt\nrename to new.txt\nindex 1111111..2222222 100644\n"
                + "--- a/old.txt\n+++ b/new.txt\n@@ -1 +1 @@\n-old\n+new\n");
        require(!renamed.fullContent() && renamed.before().contains("old\n") && renamed.after().contains("new\n"),
                "rename comparison uses its recorded hunks without claiming unknown full contents");
        require(!HistoricalFileReview.recorded("diff --git a/old.txt b/new.txt\nsimilarity index 100%\n"
                + "rename from old.txt\nrename to new.txt\n").available(), "metadata-only rename must not invent saved file contents");
    }

    private static void rawDiffLineEndings() {
        String crlfToLf = "--- a/example.txt\n+++ b/example.txt\n@@ -1 +1 @@\n-a\r\n+b\n";
        roundTrip("a\r\n", crlfToLf, "b\n");
        roundTrip("a\n", "@@ -1 +1 @@\n-a\n+b\r\n", "b\r\n");
        roundTrip("a\r", "@@ -1 +1 @@\n-a\r\n" + EOF + "+b\n", "b\n");
        roundTrip("a\n", "@@ -1 +1 @@\r\n-a\r\n+b\r\n", "b\n");
        HistoricalFileReview joined = compose(full("original\r\n", "a\r\n"), patch(crlfToLf));
        require(joined.fullContent(), "exact native hunk supports a full snapshot");
        equal("original\r\n", joined.before(), "full original CRLF"); equal("b\n", joined.after(), "native hunk final LF");
        joined = compose(patch(crlfToLf), patch("@@ -1 +1 @@\n-b\n+c\r\n"));
        require(joined.before().contains("a\r\n") && joined.after().contains("c\r\n"), "sparse payload CR survives composition");
        joined = compose(joined, full("c\r\n", "final\n"));
        equal("a\r\n", joined.before(), "original raw CR survives later full anchor"); equal("final\n", joined.after(), "exact LF final snapshot");
        require(!TurnReviewComposer.compose(List.of(full("original\r\n", "a\r\n"), patch("@@ -1 +1 @@\n-a\n+b\n"))).available(),
                "a patch missing original CR must not claim a proved full result");
    }

    private static HistoricalFileReview full(String before, String after) { return new HistoricalFileReview(before, after, true, true, "Saved audit fixture"); }
    private static HistoricalFileReview patch(String diff) { HistoricalFileReview value = HistoricalFileReview.recorded(diff); require(value.available(), value.note()); return value; }
    private static HistoricalFileReview compose(HistoricalFileReview... values) {
        HistoricalFileReview result = TurnReviewComposer.compose(List.of(values)); require(result.available(), result.note()); return result;
    }
    private static void roundTrip(String before, String diff, String after) {
        equal(after, UnifiedDiffApplier.apply(before, diff), "apply"); equal(before, UnifiedDiffApplier.reverseApply(after, diff), "reverse apply");
    }
    private static void reject(String before, String diff, String label) {
        try { UnifiedDiffApplier.apply(before, diff); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Accepted " + label);
    }
    private static void check(String label, Runnable test) {
        try { test.run(); System.out.println("PASS " + label); }
        catch (AssertionError | IllegalArgumentException error) { failures.add(label + ": " + error.getMessage()); System.out.println("FAIL " + label + ": " + error.getMessage()); }
    }
    private static void equal(String expected, String actual, String label) {
        if (!expected.equals(actual)) throw new AssertionError(label + " expected " + quote(expected) + ", got " + quote(actual));
    }
    private static String quote(String text) { return '"' + text.replace("\r", "\\r").replace("\n", "\\n") + '"'; }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
