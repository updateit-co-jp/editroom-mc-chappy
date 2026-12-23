package jp.updateit.editroom.mcchappy.ui;

import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/** Real cache/history code, fixed eviction boundaries, and persisted missing-data evidence. */
public final class ChangeCacheLifetimeTestMain {
    private ChangeCacheLifetimeTestMain() { }
    @FunctionalInterface private interface Check { void run(Path directory) throws Exception; }
    private record Case(String name, Check check) { }

    public static void main(String[] args) throws Exception {
        List<Case> cases = List.of(
                new Case("active turn survives 64 other history threads", ChangeCacheLifetimeTestMain::activeTurn),
                new Case("pending compact completion survives 64 completed items", ChangeCacheLifetimeTestMain::pendingItem),
                new Case("terminal turn releases its pin and restores from disk", ChangeCacheLifetimeTestMain::terminalRelease),
                new Case("server and restarted in-progress histories do not pin", ChangeCacheLifetimeTestMain::historyDoesNotPin),
                new Case("late admitted compact completion retains its retired patch", ChangeCacheLifetimeTestMain::lateCompletion),
                new Case("metadata-only aggregate retains paths and unavailable state after restart", ChangeCacheLifetimeTestMain::metadataOnly),
                new Case("aggregate gap blocks stale snapshots and same-prefix backfill", ChangeCacheLifetimeTestMain::prefixGap),
                new Case("new complete recorded operations repair an aggregate gap", ChangeCacheLifetimeTestMain::validBackfill),
                new Case("unknown aggregate paths remain incomplete after restart", ChangeCacheLifetimeTestMain::unknownPaths),
                new Case("v2 index and saved operation remain readable", ChangeCacheLifetimeTestMain::v2Compatibility),
                new Case("relative live changes retain exact turn cwd after cache eviction", ChangeCacheLifetimeTestMain::turnCwdAfterEviction),
                new Case("64 active thread hard bound preserves admitted prefixes", ChangeCacheLifetimeTestMain::allPinnedBound));
        ArrayList<String> failed = new ArrayList<>();
        Path root = Files.createTempDirectory("codex-change-cache-lifetime-");
        try {
            for (int index = 0; index < cases.size(); index++) {
                Case test = cases.get(index);
                Path directory = Files.createDirectories(root.resolve(Integer.toString(index)));
                try {
                    test.check().run(directory);
                    System.out.println("PASS " + test.name());
                } catch (Exception | AssertionError error) {
                    failed.add(test.name());
                    System.out.println("FAIL " + test.name() + ": " + error.getMessage());
                }
            }
        } finally {
            try (var files = Files.walk(root)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        System.out.println("CHANGE CACHE LIFETIME passed=" + (cases.size() - failed.size()) + " failed=" + failed.size());
        if (!failed.isEmpty()) throw new AssertionError(String.join("; ", failed));
    }

    private static FileChangeSupport support(Path directory) {
        FileChangeSupport result = new FileChangeSupport();
        result.setHistoryDirectory(directory.resolve("cache"));
        result.setThreadCwd("thread", directory);
        return result;
    }

    private static void activeTurn(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        changes.startTurn("thread", "turn", directory);
        changes.acceptEvent("item/completed", event("thread", "turn", edit("first", "before", "middle")));
        for (int index = 0; index < 64; index++) {
            changes.acceptHistoryTurns("other-" + index, directory,
                    List.of(turn("old", "completed", edit("other", "old", "new"))));
        }
        changes.setThreadCwd("thread", directory);
        // The live tracker calls started for every accepted event, not only turn/started.
        changes.startTurn("thread", "turn", directory);
        changes.acceptEvent("item/completed", event("thread", "turn", edit("second", "middle", "after")));
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().join();
        HistoricalFileReview review = changes.turnReview(reference(changes, directory, "turn"));
        requireEndpoints(review, "before", "after", "active comparison lost its first operation");
        require(!review.before().contains("middle"), "the saved before side is an incorrect suffix");
        FileChangeSupport restarted = support(directory);
        restarted.restoreTurnHistory("thread", directory);
        requireEndpoints(restarted.turnReview(reference(restarted, directory, "turn")), "before", "after",
                "complete original endpoints must also survive restart");
        require(threadCount(changes) <= 64, "active preservation must retain the 64-thread memory bound");
    }

    private static void pendingItem(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        changes.setThreadCwd("waiting", directory);
        changes.setThreadCwd("other", directory);
        changes.startTurn("waiting", "one", directory);
        changes.startTurn("other", "two", directory);
        Files.writeString(directory.resolve("a.txt"), "before\n");
        changes.acceptEvent("item/started", event("waiting", "one", pending("pending-64", "before", "after")));
        for (int index = 0; index < 64; index++) {
            Map<String, Object> item = Map.of("type", "fileChange", "id", "other-" + index, "status", "completed",
                    "changes", List.of(Map.of("path", "other" + index + ".txt", "kind", Map.of("type", "add"),
                            "diff", "other\n")));
            changes.acceptEvent("item/completed", event("other", "two", item));
        }
        Files.writeString(directory.resolve("a.txt"), "after\n");
        changes.acceptEvent("item/completed", event("waiting", "one", compact("pending-64")));
        changes.completeTurn("waiting", "one");
        changes.completeTurn("other", "two");
        changes.pendingHistoryWrites().join();
        int rows = changes.filesForTurn("waiting", "one").files().size();
        require(rows == 1, "64 unrelated completions evicted the pending patch; final rows=" + rows);
        HistoricalChangeReference reference = changes.reference("waiting", "one", TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("a.txt", "update"), directory);
        HistoricalFileReview review = changes.turnReview(reference);
        require(review != null && review.available() && review.fullContent()
                && review.before().equals("before\n") && review.after().equals("after\n"),
                "pending before snapshot and recorded patch must remain available and exact");
        require(itemCount(changes) <= 64, "active item preservation must retain the existing 64-item bound");
    }

    private static void terminalRelease(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        changes.startTurn("thread", "turn", directory);
        changes.acceptEvent("item/completed", event("thread", "turn", edit("first", "before", "after")));
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().join();
        changes.startTurn("thread", "turn", directory); // A completed replay must not pin again.
        for (int index = 0; index < 64; index++) {
            changes.acceptHistoryTurns("other-" + index, directory,
                    List.of(turn("old", "completed", edit("other", "old", "new"))));
        }
        changes.pendingHistoryWrites().join();
        require(changes.turnSummaries("thread").isEmpty(), "terminal/replayed turns must be eligible for LRU eviction");
        changes.restoreTurnHistory("thread", directory);
        requireEndpoints(changes.turnReview(reference(changes, directory, "turn")), "before", "after",
                "terminal eviction must retain its saved comparison");
        require(threadCount(changes) <= 64, "terminal history exceeded the thread bound");
    }

    private static void historyDoesNotPin(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        for (int index = 0; index < 65; index++) {
            String thread = "history-" + index;
            changes.acceptHistoryTurns(thread, directory,
                    List.of(turn("turn", "inProgress", edit("prefix", "before", "middle"))));
            changes.completeHistoryLoad(thread);
        }
        changes.pendingHistoryWrites().join();
        require(changes.turnSummaries("history-0").isEmpty(), "server inProgress status must not create a live pin");
        require(threadCount(changes) == 64, "server history must remain bounded at 64 threads");
        FileChangeSupport restarted = support(directory);
        for (int index = 0; index < 65; index++) restarted.restoreTurnHistory("history-" + index, directory);
        require(restarted.turnSummaries("history-0").isEmpty(), "restoring saved inProgress status must not create a live pin");
        require(threadCount(restarted) == 64, "restored history must remain bounded at 64 threads");
    }

    private static void lateCompletion(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        changes.startTurn("thread", "turn", directory);
        Files.writeString(directory.resolve("a.txt"), "before\n");
        changes.acceptEvent("item/started", event("thread", "turn", pending("pending", "before", "after")));
        // A completion accepted by the observer can reach it after process exit.
        changes.completeTurn("thread", "turn");
        Files.writeString(directory.resolve("a.txt"), "after\n");
        changes.acceptEvent("item/completed", event("thread", "turn", compact("pending")));
        changes.pendingHistoryWrites().join();
        require(changes.filesForTurn("thread", "turn").files().size() == 1,
                "retiring a stopped worker must retain an already-admitted compact completion");
        requireEndpoints(changes.turnReview(reference(changes, directory, "turn")), "before", "after",
                "late compact completion must retain its original comparison");
    }

    private static void metadataOnly(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        changes.startTurn("thread", "turn", directory);
        changes.acceptTurnDiff(metadata("turn", true, List.of(Map.of("path", "a.txt", "kind", "add"))));
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().join();
        require(changes.filesForTurn("thread", "turn").files().size() == 1, "metadata-only aggregate lost its filename");
        requireUnavailable(changes.turnReview(reference(changes, directory, "turn")), "metadata-only comparison");
        FileChangeSupport restarted = support(directory);
        restarted.restoreTurnHistory("thread", directory);
        require(restarted.filesForTurn("thread", "turn").files().size() == 1, "metadata-only filename lost on restart");
        requireUnavailable(restarted.turnReview(reference(restarted, directory, "turn")), "metadata-only restart");
    }

    private static FileChangeSupport savedPrefixWithGap(Path directory) {
        FileChangeSupport changes = support(directory);
        changes.startTurn("thread", "turn", directory);
        changes.acceptEvent("item/completed", event("thread", "turn", edit("first", "before", "middle")));
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().join();
        requireEndpoints(changes.turnReview(reference(changes, directory, "turn")), "before", "middle",
                "fixture must first save an available prefix snapshot");
        changes.acceptFinalTurnDiff(metadata("turn", true, List.of(Map.of("path", "a.txt", "kind", "update"))));
        changes.pendingHistoryWrites().join();
        return changes;
    }

    private static void prefixGap(Path directory) throws Exception {
        FileChangeSupport changes = savedPrefixWithGap(directory);
        requireUnavailable(changes.turnReview(reference(changes, directory, "turn")), "old prefix snapshot after missing final aggregate");
        List<Map<String, Object>> prefix = List.of(turn("turn", "completed", edit("first", "before", "middle")));
        load(changes, directory, prefix);
        requireUnavailable(changes.turnReview(reference(changes, directory, "turn")), "same-prefix authoritative backfill");
        requireUnavailable(changes.threadReview("thread", directory.resolve("a.txt")), "whole-thread comparison must not bypass the gap");
        changes.pendingHistoryWrites().join();
        FileChangeSupport restarted = support(directory);
        restarted.restoreTurnHistory("thread", directory);
        requireUnavailable(restarted.turnReview(reference(restarted, directory, "turn")), "gap after restart");
        load(restarted, directory, prefix);
        requireUnavailable(restarted.threadReview("thread", directory.resolve("a.txt")), "same-prefix restart backfill");
        restarted.pendingHistoryWrites().join();
    }

    private static void validBackfill(Path directory) throws Exception {
        FileChangeSupport changes = savedPrefixWithGap(directory);
        // An operation ID alone is not enough: its actual saved patch is still required.
        Map<String, Object> missing = Map.of("type", "fileChange", "id", "second", "status", "completed",
                "changes", List.of(Map.of("path", "a.txt", "kind", Map.of("type", "update"))));
        load(changes, directory, List.of(turn("turn", "completed", edit("first", "before", "middle"), missing)));
        HistoricalFileReview incomplete = changes.turnReview(reference(changes, directory, "turn"));
        require(incomplete == null || !incomplete.available(), "new metadata without recorded bytes must not repair a gap");
        load(changes, directory, List.of(turn("turn", "completed",
                edit("first", "before", "middle"), edit("second", "middle", "after"))));
        changes.pendingHistoryWrites().join();
        requireEndpoints(changes.turnReview(reference(changes, directory, "turn")), "before", "after",
                "a complete consistent saved operation sequence should repair the comparison");
        requireEndpoints(changes.threadReview("thread", directory.resolve("a.txt")), "before", "after",
                "repaired request must also be usable in the whole conversation");
        FileChangeSupport restarted = support(directory);
        restarted.restoreTurnHistory("thread", directory);
        requireEndpoints(restarted.turnReview(reference(restarted, directory, "turn")), "before", "after",
                "a repaired gap should remain repaired after restart");
    }

    private static void unknownPaths(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        List<Map<String, Object>> history = List.of(turn("known", "completed", edit("first", "before", "after")),
                turn("unknown", "completed"));
        load(changes, directory, history);
        // A malformed/over-budget header can leave no recognized path at all.
        changes.acceptFinalTurnDiff(metadata("unknown", false, List.of()));
        changes.completeTurn("thread", "unknown");
        changes.pendingHistoryWrites().join();
        load(changes, directory, history);
        require(changes.threadReview("thread", directory.resolve("a.txt")) == null,
                "unknown path coverage must not become complete merely after a full history read");
        changes.pendingHistoryWrites().join();
        FileChangeSupport restarted = support(directory);
        restarted.restoreTurnHistory("thread", directory);
        load(restarted, directory, history);
        require(restarted.threadReview("thread", directory.resolve("a.txt")) == null,
                "empty-path aggregate uncertainty must survive index restart");
        // Actual complete aggregate bytes are sufficient to remove unknown path uncertainty.
        restarted.acceptFinalTurnDiff(Map.of("threadId", "thread", "turnId", "unknown", "diff",
                "--- a/other.txt\n+++ b/other.txt\n@@ -1 +1 @@\n-old\n+new\n"));
        load(restarted, directory, history);
        requireEndpoints(restarted.threadReview("thread", directory.resolve("a.txt")), "before", "after",
                "a later retained complete aggregate should establish full path coverage");
        restarted.pendingHistoryWrites().join();
    }

    private static void v2Compatibility(Path directory) throws Exception {
        Path cache = Files.createDirectories(directory.resolve("cache"));
        String path = directory.resolve("a.txt").toString();
        HistoricalReviewStore store = new HistoricalReviewStore();
        store.setDirectory(cache);
        store.put(HistoricalReviewStore.key("thread", "turn", "edit", path),
                new HistoricalFileReview("v2 before\n", "v2 after\n", true, true, "v2 fixture"));
        store.pendingWrites().join();
        Path index = cache.resolve(HistoricalReviewStore.key("thread", "", "", "") + "-"
                + HistoricalReviewStore.key("thread", "turn", "", "") + ".turn-index");
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(index))) {
            out.writeInt(0x43545432);
            writeString(out, "thread"); writeString(out, "turn"); writeString(out, directory.toString());
            out.writeInt(1); writeString(out, path); writeString(out, "update");
            out.writeBoolean(true); out.writeBoolean(true); writeString(out, "");
            out.writeInt(1); writeString(out, "edit");
            out.writeInt(1); writeString(out, path); writeString(out, "update");
        }
        FileChangeSupport restarted = support(directory);
        restarted.restoreTurnHistory("thread", directory);
        require(restarted.filesForTurn("thread", "turn").files().size() == 1, "v2 filename index was rejected");
        requireEndpoints(restarted.turnReview(reference(restarted, directory, "turn")), "v2 before", "v2 after",
                "v2 saved operation sequence was rejected");
    }

    private static void turnCwdAfterEviction(Path directory) throws Exception {
        for (boolean aggregate : List.of(false, true)) {
            Path cwd = Files.createDirectories(directory.resolve(aggregate ? "aggregate" : "item"));
            FileChangeSupport changes = support(cwd);
            String owner = "active-cwd-81";
            changes.setThreadCwd(owner, cwd);
            changes.startTurn(owner, "turn", cwd);
            changes.acceptEvent("item/completed", event(owner, "turn", edit("first", "before", "middle")));
            changes.setThreadCwd(owner, cwd);
            // This is the legal interleaving after the tracker restores cwd,
            // before its notification reaches FileChangeSupport.
            for (int index = 0; index < 64; index++) {
                changes.acceptHistoryTurns("other-" + index, cwd.resolve("other"), List.of());
            }
            require(changes.cwd(owner, null) == null, "fixture must actually evict the separate thread cwd entry");
            // A concurrent full history response can still report the thread's
            // older cwd; it must not overwrite this live turn's submission base.
            var prefix = List.of(turn("turn", "inProgress", edit("first", "before", "middle")));
            changes.acceptHistoryTurns(owner, cwd.resolve("older-thread-cwd"), prefix);
            FileChangeSupport.HistoryBuilder builder = new FileChangeSupport.HistoryBuilder(cwd.resolve("older-thread-cwd"));
            builder.appendPage(prefix);
            changes.completeHistoryLoad(owner, builder);
            HistoricalChangeReference duringHistory = changes.reference(owner, "turn", TurnFileChanges.SUMMARY_ID,
                    new FileChangeRecord.File("a.txt", "update"), null);
            require(duringHistory.resolvedPath().equals(cwd.resolve("a.txt")), "history overwrote the original live cwd");
            changes.startTurn(owner, "turn", cwd);
            if (aggregate) changes.acceptTurnDiff(Map.of("threadId", owner, "turnId", "turn", "diff",
                    "--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-before\n+after\n"));
            else changes.acceptEvent("item/completed", event(owner, "turn", edit("second", "middle", "after")));
            changes.completeTurn(owner, "turn");
            changes.pendingHistoryWrites().join();
            var files = changes.filesForTurn(owner, "turn").files();
            Path expected = cwd.resolve("a.txt");
            require(files.size() == 1 && files.get(0).path().equals(expected.toString()),
                    "relative " + (aggregate ? "aggregate" : "item") + " split into wrong paths: " + files);
            HistoricalChangeReference reference = changes.reference(owner, "turn", TurnFileChanges.SUMMARY_ID,
                    new FileChangeRecord.File("a.txt", "update"), directory.resolve("wrong-fallback"));
            require(reference.resolvedPath().equals(expected), "historical reference must retain its exact turn cwd");
            requireEndpoints(changes.turnReview(reference), "before", "after", "cwd eviction changed saved endpoints");
            FileChangeSupport restarted = support(cwd);
            restarted.restoreTurnHistory(owner, cwd);
            requireEndpoints(restarted.turnReview(reference), "before", "after", "cwd eviction repair must survive restart");
        }
    }

    private static void allPinnedBound(Path directory) throws Exception {
        FileChangeSupport changes = support(directory);
        // Deliberately exceed the real three-worker contract to check the hard cache bound.
        for (int index = 0; index < 64; index++) changes.startTurn("live-" + index, "turn", directory);
        changes.acceptHistoryTurns("overflow", directory,
                List.of(turn("old", "completed", edit("other", "old", "new"))));
        require(threadCount(changes) == 64, "all-pinned cache must retain the hard 64-thread bound");
        require(changes.turnSummaries("overflow").isEmpty(), "overflow history must not evict admitted live turns");
        for (int index = 0; index < 64; index++) {
            require(changes.turnSummaries("live-" + index).containsKey("turn"), "admitted live thread was evicted");
        }
        changes.completeTurn("live-0", "turn");
        changes.acceptHistoryTurns("overflow", directory,
                List.of(turn("old", "completed", edit("other", "old", "new"))));
        require(changes.turnSummaries("overflow").containsKey("old"), "completion must release cache capacity");
        changes.pendingHistoryWrites().join();
    }

    private static int threadCount(FileChangeSupport changes) throws Exception {
        var field = FileChangeSupport.class.getDeclaredField("turnHistory"); field.setAccessible(true);
        Object history = field.get(changes);
        var threads = TurnChangeHistory.class.getDeclaredField("threads"); threads.setAccessible(true);
        return ((Map<?, ?>) threads.get(history)).size();
    }
    private static int itemCount(FileChangeSupport changes) throws Exception {
        var items = FileChangeSupport.class.getDeclaredField("byItem"); items.setAccessible(true);
        return ((Map<?, ?>) items.get(changes)).size();
    }
    private static void writeString(DataOutputStream out, String value) throws java.io.IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8); out.writeInt(bytes.length); out.write(bytes);
    }
    private static HistoricalChangeReference reference(FileChangeSupport changes, Path directory, String turn) {
        return changes.reference("thread", turn, TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("a.txt", "update"), directory);
    }
    private static Map<String, Object> metadata(String turn, boolean complete, List<Map<String, Object>> paths) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("threadId", "thread"); result.put("turnId", turn); result.put("diff", null);
        result.put("_codexFileChanges", paths); result.put("_codexFileChangesComplete", complete);
        return result;
    }
    private static Map<String, Object> event(String thread, String turn, Map<String, Object> item) {
        return Map.of("threadId", thread, "turnId", turn, "item", item);
    }
    private static Map<String, Object> edit(String id, String before, String after) {
        return item(id, "completed", before, after);
    }
    private static Map<String, Object> pending(String id, String before, String after) {
        return item(id, "inProgress", before, after);
    }
    private static Map<String, Object> item(String id, String status, String before, String after) {
        return Map.of("type", "fileChange", "id", id, "status", status, "changes", List.of(Map.of(
                "path", "a.txt", "kind", Map.of("type", "update"),
                "diff", "@@ -1 +1 @@\n-" + before + "\n+" + after + "\n")));
    }
    private static Map<String, Object> compact(String id) {
        return Map.of("type", "fileChange", "id", id, "status", "completed", "changes", List.of());
    }
    @SafeVarargs private static Map<String, Object> turn(String id, String status, Map<String, Object>... items) {
        List<Map<String, Object>> values = new ArrayList<>();
        for (Map<String, Object> item : items) values.add(item);
        return Map.of("id", id, "status", status, "items", List.copyOf(values));
    }
    private static void load(FileChangeSupport changes, Path directory, List<Map<String, Object>> turns) {
        changes.acceptHistoryTurns("thread", directory, turns);
        FileChangeSupport.HistoryBuilder builder = new FileChangeSupport.HistoryBuilder(directory);
        builder.appendPage(turns);
        changes.completeHistoryLoad("thread", builder);
    }
    private static void requireUnavailable(HistoricalFileReview review, String context) {
        require(review != null && !review.available(), context + " must explicitly remain unavailable");
    }
    private static void requireEndpoints(HistoricalFileReview review, String before, String after, String message) {
        require(review != null && review.available() && review.before().contains(before) && review.after().contains(after),
                message + (review == null ? " (null review)" : " (available=" + review.available()
                        + ", before=" + review.before().replace("\n", "\\n")
                        + ", after=" + review.after().replace("\n", "\\n") + ")"));
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
