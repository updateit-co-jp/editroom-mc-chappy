package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

public final class TurnChangeHistoryTestMain {
    private TurnChangeHistoryTestMain() { }
    public static void main(String[] args) throws Exception {
        aggregation(); composition(); diffOnly(); restart(); completedPayload(); incompleteReplay();
        patchUpdatesAndCompactCompletion(); cumulativeHistoryOrdering(); listeners();
        System.out.println("TURN RESULTS: GROUPING, DIFF-ONLY EVENTS, COMPOSITION, RESTART, PATCH UPDATES AND CHRONOLOGICAL HISTORY RECOVERY PASSED");
    }
    /** Viewers refresh on change notifications instead of polling. */
    private static void listeners() {
        TurnChangeHistory history = new TurnChangeHistory(new HistoricalReviewStore());
        java.util.ArrayList<String> seen = new java.util.ArrayList<>();
        java.util.function.Consumer<String> listener = seen::add;
        history.addListener(listener);
        history.addListener(thread -> { throw new IllegalStateException("closing viewer"); });
        Path cwd = Path.of("project").toAbsolutePath();
        history.started("thread-a", "turn-1", cwd);
        history.record("thread-a", "turn-1", new FileChangeRecord("item", List.of(new FileChangeRecord.File("A.java", "update"))), cwd);
        history.complete("thread-a", "turn-1");
        require(seen.size() >= 3 && seen.stream().allMatch("thread-a"::equals),
                "start, record and completion notify with their thread: " + seen);
        require(history.summaries("thread-a").get("turn-1").files().size() == 1,
                "a failing listener must not interrupt recording");
        history.removeListener(listener);
        int count = seen.size();
        history.record("thread-a", "turn-1", new FileChangeRecord("item-2", List.of(new FileChangeRecord.File("B.java", "add"))), cwd);
        require(seen.size() == count, "removed listeners are not called");
    }
    private static void aggregation() {
        FileChangeRecord record = TurnFileChanges.summarize(List.of(
                new FileChangeRecord("1", List.of(new FileChangeRecord.File("src/./a", "add"), new FileChangeRecord.File("b", "update"))),
                new FileChangeRecord("2", List.of(new FileChangeRecord.File("src/a", "update"), new FileChangeRecord.File("b", "delete")))));
        require(record.files().size() == 2 && record.files().get(0).marker().equals("A")
                && record.files().get(1).marker().equals("D"), "one path per turn, with net A/D/M markers");
        String multi = "diff --git a/with space.txt b/with space.txt\n--- a/with space.txt\n+++ b/with space.txt\n@@ -1 +1 @@\n--- not a path\n+++ not a path\n"
                + "diff --git a/new.txt b/new.txt\nnew file mode 100644\n--- /dev/null\n+++ b/new.txt\n@@ -0,0 +1 @@\n+new\n"
                + "diff --git a/gone.txt b/gone.txt\ndeleted file mode 100644\n--- a/gone.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-old\n";
        var patches = TurnFileChanges.splitDiff(multi);
        require(patches.size() == 3 && patches.get(0).path().equals("with space.txt"), "aggregate diff keeps spaces and ignores header-looking content");
        require(patches.get(1).kind().equals("add") && patches.get(2).kind().equals("delete"), "aggregate A/D prefixes");
        var quoted = TurnFileChanges.splitDiff("diff --git \"a/\\343\\201\\202.txt\" \"b/\\343\\201\\202.txt\"\n--- \"a/\\343\\201\\202.txt\"\n+++ \"b/\\343\\201\\202.txt\"\n@@ -1 +1 @@\n-a\n+b\n");
        require(quoted.size() == 1 && quoted.get(0).path().equals("\u3042.txt"), "Git octal UTF-8 paths decode correctly");
        var plain = TurnFileChanges.splitDiff("--- a/one\n+++ b/one\n@@ -1 +1 @@\n--- source\n+++ source\n"
                + "--- a/two\n+++ b/two\n@@ -1 +1 @@\n-a\n+b\n");
        require(plain.size() == 2 && plain.get(0).path().equals("one") && plain.get(1).path().equals("two"),
                "plain concatenated diffs split only after the previous hunk completes");
        var empty = TurnFileChanges.splitDiff("diff --git a/empty file b/empty file\nnew file mode 100644\nindex 0000000..e69de29\n");
        require(empty.size() == 1 && empty.get(0).path().equals("empty file") && empty.get(0).kind().equals("add"),
                "empty files with spaces are still present in aggregate file list");
    }
    private static void incompleteReplay() throws Exception {
        FileChangeSupport changes = new FileChangeSupport();
        Path cwd = Files.createTempDirectory("partial-replay-");
        changes.acceptHistoryTurns("thread", cwd, List.of(Map.of("id", "turn", "items",
                List.of(item("last", "completed", "middle", "last")))));
        var ref = changes.reference("thread", "turn", TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("a.txt", "update"), cwd);
        require(changes.filesForTurn("thread", "turn").files().size() == 1, "partial replay still lists known paths");
        require(changes.turnReview(ref) == null, "partial replay must not pretend the final operation is the full request");
        changes.completeTurn("thread", "turn"); changes.pendingHistoryWrites().join();
        require(changes.turnReview(ref) == null, "incomplete final suffix is never saved as an immutable full-turn result");
    }
    private static void composition() {
        HistoricalFileReview result = TurnReviewComposer.compose(List.of(recorded("one", "two"), recorded("two", "three")));
        require(result.available() && result.before().contains("one\n") && result.after().contains("three\n")
                && !result.before().contains("two\n") && !result.after().contains("two\n"), "turn comparison is first-before to last-after, not just the last edit");
        result = TurnReviewComposer.compose(List.of(recorded("one", "two"), recorded("two", "one")));
        require(result.available() && result.before().equals(result.after()), "reverted edits have no fictitious net difference");
        result = TurnReviewComposer.compose(List.of(recorded("one", "two"), recorded("WRONG", "three")));
        require(!result.available(), "inconsistent saved chain is not presented as trustworthy");
        result = TurnReviewComposer.compose(List.of(HistoricalFileReview.recordedContent("add", "one\n"), recorded("one", "two")));
        require(result.available() && result.fullContent() && result.before().isEmpty() && result.after().equals("two\n"), "add followed by update has a full empty-to-final compare");
        result = TurnReviewComposer.compose(List.of(recorded("one", "two"), HistoricalFileReview.recordedContent("delete", "two\n")));
        require(result.available() && result.before().equals("one\n") && result.after().isEmpty(), "modify followed by delete combines end points");
        result = TurnReviewComposer.compose(List.of(HistoricalFileReview.recorded("@@ -4 +4,2 @@\n-four\n+four-new\n+inserted\n"),
                HistoricalFileReview.recorded("@@ -5 +5 @@\n-inserted\n+final\n")));
        require(result.available() && result.before().contains("four\n") && result.after().contains("final\n")
                && !result.after().contains("inserted\n"), "sparse insertion coordinates compose without reading current content");
        result = TurnReviewComposer.compose(List.of(recorded("one", "two"), HistoricalFileReview.unavailable("missing")));
        require(!result.available(), "missing middle operation does not silently compare only a subset");
        HistoricalFileReview firstTurn = TurnReviewComposer.compose(List.of(recorded("one", "two"), recorded("two", "three")));
        HistoricalFileReview secondTurn = TurnReviewComposer.compose(List.of(recorded("three", "four"), recorded("four", "five")));
        result = TurnReviewComposer.compose(List.of(firstTurn, secondTurn));
        require(result.available() && result.before().contains("one\n") && result.after().contains("five\n"),
                "sparse per-turn results keep coordinates and remain composable across the conversation");
        firstTurn = TurnReviewComposer.compose(List.of(
                HistoricalFileReview.recorded("@@ -4 +4,2 @@\n-four\n+four-new\n+inserted\n"),
                HistoricalFileReview.recorded("@@ -12 +12 @@\n-eleven\n+eleven-new\n")));
        result = TurnReviewComposer.compose(List.of(firstTurn,
                HistoricalFileReview.recorded("@@ -5 +5 @@\n-inserted\n+final\n")));
        require(result.available() && result.before().contains("four\n") && result.before().contains("eleven\n")
                && result.after().contains("final\n") && !result.after().contains("inserted\n"),
                "sparse composed coordinates survive unrecorded gaps and earlier line insertions");
    }
    private static void diffOnly() throws Exception {
        Path cwd = Files.createTempDirectory("turn-diff-only-");
        FileChangeSupport changes = new FileChangeSupport(); changes.setThreadCwd("thread", cwd);
        Map<String,Object> event = Map.of("threadId", "thread", "turnId", "turn", "diff", diff("a.txt", "before", "middle"));
        changes.acceptEvent("turn/diff/updated", event);
        changes.acceptEvent("turn/diff/updated", event);
        changes.acceptTurnDiff(Map.of("threadId", "thread", "turnId", "turn", "diff", diff("a.txt", "before", "after")));
        require(changes.reviewsForThread("thread").size() == 1, "diff-only notification is visible in cumulative pane");
        require(changes.filesForTurn("thread", "turn").files().size() == 1, "aggregate replacement is idempotent");
        var ref = changes.reference("thread", "turn", TurnFileChanges.SUMMARY_ID, new FileChangeRecord.File("a.txt", "update"), cwd);
        HistoricalFileReview review = changes.turnReview(ref);
        require(review.available() && review.before().contains("before\n") && review.after().contains("after\n"), "latest aggregate diff retained, not concatenated");
        changes.acceptTurnDiff(Map.of("threadId", "thread", "turnId", "turn", "diff", ""));
        review = changes.turnReview(ref);
        require(review.available() && review.before().equals(review.after()) && changes.filesForTurn("thread", "turn").files().size() == 1,
                "empty final diff retains the touched file but removes stale earlier patch");
        require(changes.filesForTurn("other-thread", "turn").files().isEmpty(), "thread ownership isolates summaries");
    }
    private static void restart() throws Exception {
        Path cwd = Files.createTempDirectory("turn-history-"), cache = cwd.resolve("cache");
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(cache); changes.setThreadCwd("thread", cwd);
        changes.startTurn("thread", "turn-1", cwd);
        Files.writeString(cwd.resolve("a.txt"), "one\n");
        changes.acceptItem(event("turn-1", "edit-1", "inProgress", "one", "two"));
        Files.writeString(cwd.resolve("a.txt"), "two\n");
        changes.acceptEvent("item/completed", event("turn-1", "edit-1", "completed", "one", "two"));
        changes.acceptItem(event("turn-1", "edit-2", "inProgress", "two", "three"));
        Files.writeString(cwd.resolve("a.txt"), "three\n");
        changes.acceptEvent("item/completed", event("turn-1", "edit-2", "completed", "two", "three"));
        changes.completeTurn("thread", "turn-1"); changes.pendingHistoryWrites().join();
        var first = changes.reference("thread", "turn-1", TurnFileChanges.SUMMARY_ID, new FileChangeRecord.File("a.txt", "update"), cwd);
        HistoricalFileReview review = changes.turnReview(first);
        require(review.fullContent() && review.before().equals("one\n") && review.after().equals("three\n"), "live operations compose verified immutable full snapshots");
        changes.startTurn("thread", "turn-2", cwd);
        changes.acceptItem(event("turn-2", "edit-3", "inProgress", "three", "four"));
        Files.writeString(cwd.resolve("a.txt"), "four\n");
        changes.acceptEvent("item/completed", event("turn-2", "edit-3", "completed", "three", "four"));
        changes.completeTurn("thread", "turn-2"); changes.pendingHistoryWrites().join();
        Files.delete(cwd.resolve("a.txt"));
        FileChangeSupport restored = new FileChangeSupport(); restored.setHistoryDirectory(cache); restored.restoreTurnHistory("thread", cwd);
        require(restored.turnSummaries("thread").size() == 2 && restored.reviewsForThread("thread").size() == 1, "restart restores each request and deduplicated cumulative pane");
        require(restored.turnReview(first).after().equals("three\n"), "later edits, deletion and restart cannot alter previous request compare");
        require(restored.filesForTurn("thread", "turn-2").files().size() == 1, "same file remains separately reachable in next request");
        // Aggregate-only history has no server fileChange item to reconstruct its paths from.
        restored.setThreadCwd("thread", cwd);
        restored.acceptTurnDiff(Map.of("threadId", "thread", "turnId", "turn-3", "diff", diff("only.txt", "old", "saved")));
        restored.completeTurn("thread", "turn-3"); restored.pendingHistoryWrites().join();
        FileChangeSupport again = new FileChangeSupport(); again.setHistoryDirectory(cache); again.restoreTurnHistory("thread", cwd);
        require(again.filesForTurn("thread", "turn-3").files().size() == 1, "diff-only file list survives restart without a server operation item");
        var only = again.reference("thread", "turn-3", TurnFileChanges.SUMMARY_ID, new FileChangeRecord.File("only.txt", "update"), cwd);
        require(again.turnReview(only).after().contains("saved\n"), "diff-only comparison persists before releasing memory");
    }
    private static void completedPayload() throws Exception {
        FileChangeSupport changes = new FileChangeSupport(); Path cwd = Files.createTempDirectory("final-items-");
        var one = item("one", "completed", "first", "middle");
        var two = item("two", "completed", "middle", "last");
        changes.acceptHistoryTurns("thread", cwd, List.of(Map.of("id", "turn", "items", List.of(one, two))));
        require(changes.filesForTurn("thread", "turn").files().size() == 1, "turn/completed items recover missed live item notifications");
        changes.completeHistoryLoad("thread");
        var ref = changes.reference("thread", "turn", TurnFileChanges.SUMMARY_ID, new FileChangeRecord.File("a.txt", "update"), cwd);
        require(changes.turnReview(ref).after().contains("last\n"), "final payload combines all operations");
        var noStatus = new java.util.LinkedHashMap<String,Object>(item("no-status", "completed", "a", "b")); noStatus.remove("status");
        changes.acceptEvent("item/completed", Map.of("threadId", "thread", "turnId", "missing-status", "item", noStatus));
        require(changes.filesForTurn("thread", "missing-status").files().size() == 1, "terminal event with omitted status remains visible");
        changes.acceptEvent("item/completed", Map.of("threadId", "thread", "turnId", "failed", "item", item("fail", "failed", "a", "b")));
        require(changes.filesForTurn("thread", "failed").files().isEmpty(), "failed patch excluded");
    }
    private static void patchUpdatesAndCompactCompletion() throws Exception {
        Path cwd = Files.createTempDirectory("patch-updated-");
        Files.writeString(cwd.resolve("a.txt"), "old\n");
        FileChangeSupport changes = new FileChangeSupport(); changes.setThreadCwd("thread", cwd);
        changes.startTurn("thread", "turn", cwd);
        changes.acceptEvent("item/started", Map.of("threadId", "thread", "turnId", "turn", "item",
                Map.of("id", "edit", "type", "fileChange", "status", "inProgress", "changes", List.of())));
        // The real protocol delta has itemId/changes at the top level, not a nested item.
        changes.acceptEvent("item/fileChange/patchUpdated", Map.of("threadId", "thread", "turnId", "turn", "itemId", "edit",
                "changes", List.of(Map.of("path", "a.txt", "kind", Map.of("type", "update"), "diff", patch("old", "new")))));
        require(changes.reviewsForThread("thread").isEmpty(), "an in-progress patch is not published as a successful edit");
        Files.writeString(cwd.resolve("a.txt"), "new\n");
        changes.acceptEvent("item/completed", Map.of("threadId", "thread", "turnId", "turn", "item",
                Map.of("id", "edit", "type", "fileChange", "changes", List.of())));
        require(changes.reviewsForThread("thread").size() == 1 && changes.filesForTurn("thread", "turn").files().size() == 1,
                "compact completion retains paths delivered by the patch update");
        var ref = changes.reference("thread", "turn", TurnFileChanges.SUMMARY_ID, new FileChangeRecord.File("a.txt", "update"), cwd);
        HistoricalFileReview review = changes.turnReview(ref);
        require(review.available() && review.before().equals("old\n") && review.after().equals("new\n"),
                "patch-updated diff produces verified before/after contents");
        // A replay with a metadata-only change must not replace the saved patch or original snapshot.
        Files.writeString(cwd.resolve("a.txt"), "later user edit\n");
        changes.acceptEvent("item/completed", Map.of("threadId", "thread", "turnId", "turn", "item",
                Map.of("id", "edit", "type", "fileChange", "status", "completed", "changes",
                        List.of(Map.of("path", "a.txt", "kind", Map.of("type", "update"))))));
        review = changes.turnReview(ref);
        require(review.before().equals("old\n") && review.after().equals("new\n"), "compact replay cannot replace immutable contents with today's file");
        changes.acceptEvent("item/fileChange/patchUpdated", Map.of("threadId", "thread", "turnId", "declined", "itemId", "bad",
                "changes", List.of(Map.of("path", "bad.txt", "kind", Map.of("type", "add"), "diff", "not applied\n"))));
        changes.acceptEvent("item/completed", Map.of("threadId", "thread", "turnId", "declined", "item",
                Map.of("id", "bad", "type", "fileChange", "status", "declined", "changes", List.of())));
        require(changes.filesForTurn("thread", "declined").files().isEmpty(), "declined patch deltas do not create changed-file history");
    }
    private static void cumulativeHistoryOrdering() throws Exception {
        Path cwd = Files.createTempDirectory("cumulative-order-");
        FileChangeSupport changes = new FileChangeSupport(); changes.setThreadCwd("thread", cwd);
        // A live latest turn arrives before the asynchronous ascending history backfill.
        changes.startTurn("thread", "latest", cwd);
        Files.writeString(cwd.resolve("a.txt"), "two\n");
        changes.acceptItem(event("latest", "last", "inProgress", "two", "three"));
        Files.writeString(cwd.resolve("a.txt"), "three\n");
        changes.acceptItem(event("latest", "last", "completed", "two", "three"));
        List<Map<String, Object>> saved = List.of(
                Map.of("id", "oldest", "items", List.of(item("first", "completed", "zero", "one"))),
                Map.of("id", "middle", "items", List.of(item("second", "completed", "one", "two"))),
                Map.of("id", "latest", "items", List.of(item("last", "completed", "two", "three"))));
        changes.acceptHistoryTurns("thread", cwd, saved);
        FileChangeSupport.HistoryBuilder order = new FileChangeSupport.HistoryBuilder(cwd, false);
        order.appendPage(saved);
        changes.completeHistoryLoad("thread", order);
        Files.writeString(cwd.resolve("a.txt"), "unrelated current contents\n");
        HistoricalFileReview combined = changes.threadReview("thread", cwd.resolve("a.txt"));
        require(combined.available() && combined.before().contains("zero\n") && combined.after().contains("three\n")
                && !combined.after().contains("unrelated"), "cumulative comparison uses chronological saved turns, never current disk");
        require(changes.turnSummaries("thread").keySet().stream().toList().equals(List.of("oldest", "middle", "latest")),
                "history backfill orders older turns before already-received live results");

        FileChangeSupport sameTurn = new FileChangeSupport(); sameTurn.setThreadCwd("thread", cwd);
        sameTurn.acceptHistoryTurns("thread", cwd, List.of(Map.of("id", "turn", "items", List.of(item("second", "completed", "one", "two")))));
        List<Map<String, Object>> full = List.of(Map.of("id", "turn", "items", List.of(
                item("first", "completed", "zero", "one"), item("second", "completed", "one", "two"))));
        sameTurn.acceptHistoryTurns("thread", cwd, full);
        order = new FileChangeSupport.HistoryBuilder(cwd, false); order.appendPage(full); sameTurn.completeHistoryLoad("thread", order);
        var ref = sameTurn.reference("thread", "turn", TurnFileChanges.SUMMARY_ID, new FileChangeRecord.File("a.txt", "update"), cwd);
        combined = sameTurn.turnReview(ref);
        require(combined.available() && combined.before().contains("zero\n") && combined.after().contains("two\n"),
                "complete history repairs operation order after a suffix was received first");

        FileChangeSupport diffOnly = new FileChangeSupport(); diffOnly.setThreadCwd("thread", cwd);
        diffOnly.acceptTurnDiff(Map.of("threadId", "thread", "turnId", "turn", "diff", diff("only.txt", "before", "after")));
        require(diffOnly.hasThreadIndex("thread"), "a retained aggregate-only index is not treated as an empty evicted thread");
        require(diffOnly.threadReview("thread", cwd.resolve("only.txt")) == null,
                "only knowing the latest turn cannot prove the whole conversation comparison");
        diffOnly.completeHistoryLoad("thread");
        combined = diffOnly.threadReview("thread", cwd.resolve("only.txt"));
        require(combined.available() && combined.before().contains("before\n") && combined.after().contains("after\n"),
                "aggregate-only cumulative comparison uses its saved diff instead of blank placeholder review contents");

        // Stored history can hold combined sparse text with display annotations, without @@ coordinates.
        Path cache = cwd.resolve("legacy-cache");
        HistoricalReviewStore legacy = new HistoricalReviewStore(); legacy.setDirectory(cache);
        legacy.put(HistoricalReviewStore.key("thread", "old", TurnFileChanges.SUMMARY_ID, cwd.resolve("a.txt").toString()),
                new HistoricalFileReview("zero\n[Unrecorded unchanged tail]\n", "two\n[Unrecorded unchanged tail]\n",
                        false, true, "Legacy sparse summary"));
        legacy.pendingWrites().join();
        FileChangeSupport oldCache = new FileChangeSupport(); oldCache.setHistoryDirectory(cache);
        List<Map<String, Object>> legacyTurns = List.of(Map.of("id", "old", "items", List.of(
                item("first", "completed", "zero", "one"), item("second", "completed", "one", "two"))),
                Map.of("id", "new", "items", List.of(item("third", "completed", "two", "three"))));
        oldCache.acceptHistoryTurns("thread", cwd, legacyTurns);
        order = new FileChangeSupport.HistoryBuilder(cwd, false); order.appendPage(legacyTurns);
        oldCache.completeHistoryLoad("thread", order);
        combined = oldCache.threadReview("thread", cwd.resolve("a.txt"));
        require(combined.available() && combined.before().contains("zero\n") && combined.after().contains("three\n"),
                "older stored sparse summaries recover composable coordinates from their saved operation history");
    }
    private static Map<String,Object> event(String turn, String id, String status, String before, String after) {
        return Map.of("threadId", "thread", "turnId", turn, "item", item(id, status, before, after));
    }
    private static Map<String,Object> item(String id, String status, String before, String after) {
        return Map.of("type", "fileChange", "id", id, "status", status, "changes", List.of(Map.of("path", "a.txt", "kind", "update", "diff", patch(before, after))));
    }
    private static String diff(String path, String before, String after) { return "diff --git a/" + path + " b/" + path + "\n--- a/" + path + "\n+++ b/" + path + "\n" + patch(before, after); }
    private static String patch(String before, String after) { return "@@ -1 +1 @@\n-" + before + "\n+" + after + "\n"; }
    private static HistoricalFileReview recorded(String before, String after) { return HistoricalFileReview.recorded(patch(before, after)); }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
