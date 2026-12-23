package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/** Restart regressions driven by real recorded patches and real cache files. */
public final class ChangeHistoryPersistenceTestMain {
    private ChangeHistoryPersistenceTestMain() { }

    public static void main(String[] args) throws Exception {
        boolean probe = args.length != 0 && "--probe".equals(args[0]);
        Path root = Files.createTempDirectory("codex-history-persistence-");
        try {
            exclusionPolicy(root.resolve("exclusions"));
            recoveredAfterEmptyCompletion(root.resolve("late"), probe);
            serverOnlyHistory(root.resolve("server"), probe);
            repairCorruptSnapshot(root.resolve("corrupt"), probe);
            immutableAfterMemoryEviction(root.resolve("eviction"), probe);
            recoveredOrderSurvivesRestart(root.resolve("order"), probe);
            lateFullHistoryReplacesDerivedSuffix(root.resolve("suffix"), probe);
            activePrefixRemainsRefreshable(root.resolve("active"), probe);
            legacyIndexRemainsReadable(root.resolve("legacy"));
            failedIndexReplacementKeepsSavedHistory(root.resolve("index-failure"), probe);
        } finally {
            try (var files = Files.walk(root)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        System.out.println(probe ? "HISTORY PERSISTENCE PROBE COMPLETED"
                : "HISTORY RESTART / LATE BACKFILL / CACHE REPAIR / ORDER / ACTIVE PREFIX / V1 COMPATIBILITY PASSED");
    }

    private static void exclusionPolicy(Path directory) throws Exception {
        Files.createDirectories(directory);
        TurnChangeHistory history = new TurnChangeHistory(new HistoricalReviewStore());
        history.setDirectory(directory);
        String ignored = directory.resolve("nested/bin/A.class").toString();
        String kept = directory.resolve("src/Main.java").toString();
        history.configureExclusions("policy-thread", "turn", List.of(".*[/]bin[/].*"));
        history.started("policy-thread", "turn", directory);
        FileChangeRecord record = new FileChangeRecord("edit", List.of(new FileChangeRecord.File(ignored, "add"), new FileChangeRecord.File(kept, "add")));
        history.record("policy-thread", "turn", record, directory);
        if (history.summary("policy-thread", "turn").files().size() != 1) throw new AssertionError("explicit excluded edit");
        history.complete("policy-thread", "turn"); history.pendingWrites().join();
        TurnChangeHistory restored = new TurnChangeHistory(new HistoricalReviewStore());
        restored.setDirectory(directory); restored.restore("policy-thread", directory);
        restored.record("policy-thread", "turn", record, directory);
        if (restored.summary("policy-thread", "turn").files().size() != 1 || !restored.excluded("policy-thread", "turn", Path.of(ignored))) throw new AssertionError("exclusion replay after restart");
        restored.pendingWrites().join();
        System.out.println("EXCLUSION POLICY / EXPLICIT EDIT / RESTART REPLAY PASSED");
    }

    private static void recoveredAfterEmptyCompletion(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
        changes.startTurn("thread", "turn", directory);
        changes.completeTurn("thread", "turn");
        load(changes, directory, "turn", "edit", "before", "after");
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().join();
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        restarted.restoreTurnHistory("thread", directory);
        int rows = restarted.filesForTurn("thread", "turn").files().size();
        HistoricalFileReview review = restarted.turnReview(reference(restarted, directory, "turn"));
        boolean compared = review != null && review.available() && review.after().contains("after");
        System.out.println("late history after empty completion: restored rows=" + rows + ", compare=" + compared);
        if (!probe) require(rows == 1 && compared, "late recovered changes must survive a restart");
    }

    private static void serverOnlyHistory(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
        load(changes, directory, "turn", "edit", "before", "after");
        changes.pendingHistoryWrites().join();
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        restarted.restoreTurnHistory("thread", directory);
        int rows = restarted.filesForTurn("thread", "turn").files().size();
        HistoricalFileReview review = restarted.turnReview(reference(restarted, directory, "turn"));
        boolean compared = review != null && review.available() && review.after().contains("after");
        System.out.println("server-only full history: restored rows=" + rows + ", compare=" + compared);
        if (!probe) require(rows == 1 && compared, "read-only history backfill must persist its index and comparison sequence");
    }

    private static void repairCorruptSnapshot(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        String key = HistoricalReviewStore.key("thread", "turn", "edit", "file.txt");
        Files.write(directory.resolve(key + ".snapshot"), new byte[] { 0, 1, 2 });
        HistoricalReviewStore cache = new HistoricalReviewStore(); cache.setDirectory(directory);
        require(cache.get(key) == null, "corrupt cache must not be interpreted as valid content");
        cache.put(key, new HistoricalFileReview("before\n", "after\n", true, true, "saved"));
        cache.pendingWrites().join();
        HistoricalReviewStore restarted = new HistoricalReviewStore(); restarted.setDirectory(directory);
        HistoricalFileReview review = restarted.get(key);
        boolean repaired = review != null && review.available() && review.after().equals("after\n");
        System.out.println("corrupt snapshot repaired by recorded history: " + repaired);
        if (!probe) require(repaired, "a valid recovered snapshot must replace a corrupt cache entry");
    }

    private static void immutableAfterMemoryEviction(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        String key = HistoricalReviewStore.key("thread", "turn", "edit", "file.txt");
        HistoricalReviewStore cache = new HistoricalReviewStore(); cache.setDirectory(directory);
        cache.put(key, new HistoricalFileReview("before\n", "after\n", true, true, "original"));
        cache.pendingWrites().join();
        for (int index = 0; index < 130; index++) {
            cache.put(HistoricalReviewStore.key("other", "turn", Integer.toString(index), "file.txt"),
                    new HistoricalFileReview("x", "y", true, true, "other"));
        }
        cache.pendingWrites().join();
        cache.put(key, new HistoricalFileReview("later\n", "different\n", true, true, "duplicate"));
        HistoricalFileReview immediate = cache.get(key);
        cache.pendingWrites().join();
        HistoricalFileReview current = cache.get(key);
        HistoricalReviewStore restarted = new HistoricalReviewStore(); restarted.setDirectory(directory);
        HistoricalFileReview disk = restarted.get(key);
        boolean immutable = immediate != null && immediate.after().equals("after\n")
                && current != null && disk != null && current.after().equals("after\n") && disk.after().equals("after\n");
        System.out.println("duplicate after memory eviction retains original snapshot: " + immutable);
        if (!probe) require(immutable, "memory eviction must not change the immutable comparison visible before restart");
    }

    private static void recoveredOrderSurvivesRestart(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
        // A live latest result was persisted before its earlier server history arrived.
        changes.startTurn("thread", "latest", directory);
        changes.acceptHistoryTurns("thread", directory, List.of(turn("latest", "completed", edit("last", "two", "three"))));
        changes.completeTurn("thread", "latest"); changes.pendingHistoryWrites().join();
        List<Map<String,Object>> history = List.of(turn("oldest", "completed", edit("first", "zero", "one")),
                turn("middle", "completed", edit("second", "one", "two")),
                turn("latest", "completed", edit("last", "two", "three")));
        changes.acceptHistoryTurns("thread", directory, history);
        changes.completeTurn("thread", "oldest"); changes.pendingHistoryWrites().join();
        changes.completeTurn("thread", "middle"); changes.pendingHistoryWrites().join();
        finishHistory(changes, directory, history);
        changes.pendingHistoryWrites().join();
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        restarted.restoreTurnHistory("thread", directory);
        List<String> order = List.copyOf(restarted.turnSummaries("thread").keySet());
        System.out.println("authoritative chronological order after restart: " + order);
        if (!probe) require(order.equals(List.of("oldest", "middle", "latest")),
                "disk file modification time must not replace authoritative turn order");
        // Evict the in-memory thread, then recover its exact order and saved comparison again.
        for (int index = 0; index < 65; index++) {
            restarted.startTurn("other-" + index, "turn", directory);
            restarted.completeTurn("other-" + index, "turn");
        }
        restarted.restoreTurnHistory("thread", directory);
        HistoricalFileReview oldest = restarted.turnReview(reference(restarted, directory, "oldest"));
        if (!probe) require(List.copyOf(restarted.turnSummaries("thread").keySet()).equals(order)
                && oldest != null && oldest.available() && oldest.before().contains("zero"),
                "thread eviction must fall back to complete persisted metadata");
    }

    private static void lateFullHistoryReplacesDerivedSuffix(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
        changes.startTurn("thread", "turn", directory);
        changes.acceptHistoryTurns("thread", directory, List.of(turn("turn", "completed", edit("second", "middle", "last"))));
        changes.completeTurn("thread", "turn"); changes.pendingHistoryWrites().join();
        HistoricalChangeReference reference = reference(changes, directory, "turn");
        require(changes.turnReview(reference).before().contains("middle"), "probe must have saved a suffix first");
        List<Map<String,Object>> full = List.of(turn("turn", "completed",
                edit("first", "first", "middle"), edit("second", "middle", "last")));
        changes.acceptHistoryTurns("thread", directory, full);
        finishHistory(changes, directory, full);
        changes.pendingHistoryWrites().join();
        HistoricalFileReview review = changes.turnReview(reference);
        boolean repaired = review != null && review.available() && review.before().contains("first")
                && !review.before().contains("middle") && review.after().contains("last");
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        restarted.restoreTurnHistory("thread", directory);
        HistoricalFileReview saved = restarted.turnReview(reference);
        repaired &= saved != null && saved.available() && saved.before().contains("first") && saved.after().contains("last");
        System.out.println("full backfill replaces earlier derived suffix, including after restart: " + repaired);
        if (!probe) require(repaired, "an immutable derived suffix must not hide newly discovered earlier operations");
    }

    private static void activePrefixRemainsRefreshable(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
        List<Map<String,Object>> prefix = List.of(turn("turn", "inProgress", edit("first", "zero", "one")));
        changes.acceptHistoryTurns("thread", directory, prefix);
        finishHistory(changes, directory, prefix);
        changes.pendingHistoryWrites().join();
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        restarted.restoreTurnHistory("thread", directory);
        boolean indexed = restarted.filesForTurn("thread", "turn").files().size() == 1;
        boolean refreshNeeded = restarted.turnReview(reference(restarted, directory, "turn")) == null;
        List<Map<String,Object>> full = List.of(turn("turn", "completed",
                edit("first", "zero", "one"), edit("second", "one", "two")));
        restarted.acceptHistoryTurns("thread", directory, full);
        finishHistory(restarted, directory, full);
        restarted.completeTurn("thread", "turn"); restarted.pendingHistoryWrites().join();
        HistoricalFileReview finalReview = restarted.turnReview(reference(restarted, directory, "turn"));
        boolean finalResult = finalReview != null && finalReview.available()
                && finalReview.before().contains("zero") && finalReview.after().contains("two");
        System.out.println("active prefix: restored rows=" + indexed + ", requires refresh=" + refreshNeeded
                + ", later final comparison=" + finalResult);
        if (!probe) require(indexed && refreshNeeded && finalResult,
                "active history must retain its filename index without freezing an incomplete comparison");
    }

    private static void legacyIndexRemainsReadable(Path directory) throws Exception {
        Files.createDirectories(directory);
        String path = directory.resolve("file.txt").toString();
        HistoricalReviewStore cache = new HistoricalReviewStore(); cache.setDirectory(directory);
        cache.put(HistoricalReviewStore.key("thread", "turn", TurnFileChanges.SUMMARY_ID, path),
                new HistoricalFileReview("legacy before\n", "legacy after\n", true, true, "v1 cache"));
        cache.pendingWrites().join();
        String file = HistoricalReviewStore.key("thread", "", "", "") + "-"
                + HistoricalReviewStore.key("thread", "turn", "", "") + ".turn-index";
        try (var out = new java.io.DataOutputStream(Files.newOutputStream(directory.resolve(file)))) {
            out.writeInt(0x43545431);
            writeString(out, "thread"); writeString(out, "turn"); writeString(out, directory.toString());
            out.writeInt(1); writeString(out, path); writeString(out, "update");
        }
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        restarted.restoreTurnHistory("thread", directory);
        HistoricalFileReview review = restarted.turnReview(reference(restarted, directory, "turn"));
        require(restarted.filesForTurn("thread", "turn").files().size() == 1
                && review != null && review.available() && review.after().equals("legacy after\n"),
                "existing v1 filename indices and immutable snapshots remain readable");
        System.out.println("v1 index and snapshot compatibility: true");
    }

    private static void writeString(java.io.DataOutputStream out, String text) throws java.io.IOException {
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(bytes.length); out.write(bytes);
    }

    private static void failedIndexReplacementKeepsSavedHistory(Path directory, boolean probe) throws Exception {
        Files.createDirectories(directory);
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
        load(changes, directory, "turn", "edit", "before", "after");
        changes.completeTurn("thread", "turn"); changes.pendingHistoryWrites().join();
        Path index = directory.resolve(HistoricalReviewStore.key("thread", "", "", "") + "-"
                + HistoricalReviewStore.key("thread", "turn", "", "") + ".turn-index");
        byte[] previous = Files.readAllBytes(index);
        HistoricalReviewStore snapshots = new HistoricalReviewStore(); snapshots.setDirectory(directory);
        TurnChangeHistory history = new TurnChangeHistory(snapshots); history.setDirectory(directory);
        history.restore("thread", directory);
        // Oversized metadata cannot replace a previously readable index with one
        // the bounded reader would reject on the next launch.
        history.record("thread", "turn", new FileChangeRecord("oversized", List.of(
                new FileChangeRecord.File("x".repeat(1_048_600), "update"))), directory);
        history.complete("thread", "turn"); history.pendingWrites().join();
        snapshots.pendingWrites().join();
        boolean preserved = java.util.Arrays.equals(previous, Files.readAllBytes(index));
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        restarted.restoreTurnHistory("thread", directory);
        HistoricalFileReview review = restarted.turnReview(reference(restarted, directory, "turn"));
        preserved &= restarted.filesForTurn("thread", "turn").files().size() == 1
                && review != null && review.available();
        if (!probe) require(preserved, "a failed replacement must preserve the previous readable index and comparison");
        System.out.println("failed oversized replacement preserves previous index: " + preserved);
    }

    private static HistoricalChangeReference reference(FileChangeSupport changes, Path cwd, String turn) {
        return changes.reference("thread", turn, TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("file.txt", "update"), cwd);
    }

    private static void load(FileChangeSupport changes, Path cwd, String turn, String id, String before, String after) {
        var turns = List.of(turn(turn, "completed", edit(id, before, after)));
        changes.acceptHistoryTurns("thread", cwd, turns);
        finishHistory(changes, cwd, turns);
    }

    @SafeVarargs
    private static Map<String,Object> turn(String turn, String status, Map<String,Object>... items) {
        java.util.ArrayList<Map<String,Object>> records = new java.util.ArrayList<>();
        for (Map<String,Object> item : items) records.add(item);
        return Map.of("id", turn, "status", status, "items", List.copyOf(records));
    }

    private static Map<String,Object> edit(String id, String before, String after) {
        return Map.of("id", id, "type", "fileChange", "status", "completed", "changes", List.of(Map.of(
                "path", "file.txt", "kind", Map.of("type", "update"), "diff",
                "--- a/file.txt\n+++ b/file.txt\n@@ -1 +1 @@\n-" + before + "\n+" + after + "\n")));
    }

    private static void finishHistory(FileChangeSupport changes, Path cwd, List<Map<String,Object>> turns) {
        FileChangeSupport.HistoryBuilder order = new FileChangeSupport.HistoryBuilder(cwd, false);
        order.appendPage(turns);
        changes.completeHistoryLoad("thread", order);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
