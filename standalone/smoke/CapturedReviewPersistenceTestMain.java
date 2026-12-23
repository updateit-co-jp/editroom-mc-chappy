package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/** Real filesystem captures through the production durable history path. */
public final class CapturedReviewPersistenceTestMain {
    private static int passed;
    private static int failed;

    private CapturedReviewPersistenceTestMain() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codex-captured-persistence-");
        try {
            run("sixteen complete comparisons survive a stalled writer", () -> slowWriter(root.resolve("slow")));
            run("capture waits for an already full notification queue", () -> fullQueue(root.resolve("full")));
            run("binary and size reasons, and lossy text, survive restart", () -> unavailableReasons(root.resolve("reasons")));
            run("replayed capture preserves original bytes and unavailable reason", () -> immutableReplay(root.resolve("immutable")));
            run("failed disk save keeps rows and reports incomplete durability", () -> failedSave(root.resolve("failed")));
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("CAPTURED REVIEW PERSISTENCE: " + passed + " PASS / " + failed + " FAIL");
        if (failed != 0) throw new AssertionError(failed + " captured-review persistence regressions failed");
    }

    private static void fullQueue(Path base) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        Files.writeString(path, "before\n");
        WorkspaceChangeCapture.Snapshot baseline = capture(project);
        Files.writeString(path, "after\n");
        WorkspaceChangeCapture.Result result = baseline.finish();
        Path history = base.resolve("history");
        FileChangeSupport changes = collector(history, project);
        HistoricalReviewStore store = store(changes);
        CompletableFuture<Void> releaseDisk = new CompletableFuture<>();
        field(HistoricalReviewStore.class, "writes").set(store, releaseDisk);
        String text = "queued notification text\n".repeat(24_000).substring(0, 512 * 1024);
        for (int index = 0; index < 8; index++) {
            store.put("earlier-notification-" + index, new HistoricalFileReview(text, text, true, true, ""));
        }
        require(field(HistoricalReviewStore.class, "pendingChars").getLong(store) == 8L * 1024 * 1024,
                "fixture must saturate the existing text write-queue bound");
        CompletableFuture<Void> collection = CompletableFuture.runAsync(() ->
                changes.recordWorkspaceChanges("thread", "turn", project, result, null));
        boolean waited = false;
        try {
            try { collection.get(200, TimeUnit.MILLISECONDS); }
            catch (TimeoutException expected) { waited = true; }
            synchronized (store) {
                require(field(HistoricalReviewStore.class, "pendingChars").getLong(store) <= 8L * 1024 * 1024,
                        "capture admission exceeded the full queue's existing bound");
            }
        } finally { releaseDisk.complete(null); }
        collection.get(10, TimeUnit.SECONDS);
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().get(10, TimeUnit.SECONDS);
        HistoricalFileReview review = read(restore(history, project), project, path);
        require(waited, "capture was dropped or published before the full write queue drained");
        require(review != null && review.available() && "before\n".equals(review.before())
                && "after\n".equals(review.after()), "full notification queue lost the captured comparison");
    }

    private static void slowWriter(Path base) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        String before = "b".repeat(512 * 1024), after = "a".repeat(512 * 1024);
        for (int index = 0; index < 16; index++) Files.writeString(project.resolve("file" + index + ".txt"), before);
        WorkspaceChangeCapture.Snapshot baseline = capture(project);
        for (int index = 0; index < 16; index++) Files.writeString(project.resolve("file" + index + ".txt"), after);
        WorkspaceChangeCapture.Result result = baseline.finish();
        require(result.complete() && result.changes().size() == 16
                && result.changes().stream().allMatch(WorkspaceChangeCapture.Change::available),
                "all sixteen actual filesystem changes must fit the normal capture bounds");
        Path history = base.resolve("history");
        FileChangeSupport changes = collector(history, project);
        HistoricalReviewStore store = store(changes);
        // Stall the existing serialized disk queue, without replacing the writer
        // implementation. The production capture has to handle its backpressure.
        CompletableFuture<Void> releaseDisk = new CompletableFuture<>();
        field(HistoricalReviewStore.class, "writes").set(store, releaseDisk);
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<Void> collection = CompletableFuture.runAsync(() -> {
            started.countDown();
            changes.recordWorkspaceChanges("thread", "turn", project, result, null);
        });
        boolean waitedForDisk = false;
        try {
            require(started.await(2, TimeUnit.SECONDS), "capture persistence did not start");
            try { collection.get(200, TimeUnit.MILLISECONDS); }
            catch (TimeoutException expected) { waitedForDisk = true; }
            CompletableFuture.runAsync(() -> store.put("notification-probe",
                    new HistoricalFileReview("before", "after", true, true, "notification")))
                    .get(2, TimeUnit.SECONDS);
            synchronized (store) {
                require(field(HistoricalReviewStore.class, "pendingChars").getLong(store) <= 8L * 1024 * 1024,
                        "pending text exceeded the existing 8 MiB bound");
                require(field(HistoricalReviewStore.class, "pendingCount").getInt(store) <= 128,
                        "pending writes exceeded the existing count bound");
            }
        } finally { releaseDisk.complete(null); }
        collection.get(15, TimeUnit.SECONDS);
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().get(15, TimeUnit.SECONDS);
        FileChangeSupport restored = restore(history, project);
        int available = 0;
        for (int index = 0; index < 16; index++) {
            HistoricalFileReview review = read(restored, project, project.resolve("file" + index + ".txt"));
            if (review != null && review.available() && review.fullContent()
                    && before.equals(review.before()) && after.equals(review.after())) available++;
        }
        System.out.println("  captured=16, rows=" + restored.filesForTurn("thread", "turn").files().size()
                + ", exact restored comparisons=" + available + ", waited for disk=" + waitedForDisk);
        require(available == 16, "only " + available + "/16 complete comparisons survived the stalled writer");
        require(waitedForDisk, "capture publication did not wait for durable snapshot writes");
    }

    private static void unavailableReasons(Path base) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path binary = project.resolve("binary.bin"), oversized = project.resolve("oversized.txt"),
                invalid = project.resolve("invalid-utf8.txt");
        Files.write(binary, new byte[] { 0, 1, 2 });
        Files.writeString(oversized, "b".repeat(256));
        Files.write(invalid, new byte[] { (byte) 0xc3, 0x28 });
        WorkspaceChangeCapture.Snapshot baseline = WorkspaceChangeCapture.capture(List.of(project),
                ignored -> StandardCharsets.UTF_8, new WorkspaceChangeCapture.Limits(100, 1024 * 1024,
                        5_000, 1024 * 1024, 128));
        Files.write(binary, new byte[] { 0, 1, 3 });
        Files.writeString(oversized, "a".repeat(256));
        Files.write(invalid, new byte[] { (byte) 0xc3, 0x29 });
        WorkspaceChangeCapture.Result result = baseline.finish();
        require(result.complete() && result.changes().size() == 3, "raw-byte capture must detect all unavailable text changes");
        Path history = base.resolve("history");
        FileChangeSupport changes = collector(history, project);
        changes.recordWorkspaceChanges("thread", "turn", project, result, null);
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
        FileChangeSupport restored = restore(history, project);
        for (WorkspaceChangeCapture.Change change : result.changes()) {
            HistoricalFileReview live = read(changes, project, change.path());
            HistoricalFileReview saved = read(restored, project, change.path());
            System.out.println("  " + change.path().getFileName() + ": scanner=" + change.note()
                    + "; restored=" + (saved == null ? null : saved.note()));
            if (change.path().equals(invalid.toRealPath())) {
                require(change.available(), "malformed text must still produce a comparison");
                require(live != null && live.available() && live.fullContent()
                        && "�(".equals(live.before()) && "�)".equals(live.after()),
                        "live comparison must show the replacement character and the changed text");
                require(saved != null && saved.available() && saved.fullContent()
                        && live.before().equals(saved.before()) && live.after().equals(saved.after()),
                        "restart must retain the same lossy comparison");
                continue;
            }
            require(!change.available() && change.note() != null && !change.note().isBlank(),
                    "fixture must have a specific text-unavailability reason");
            require(live != null && !live.available() && change.note().equals(live.note()),
                    "live comparison discarded the actual unavailable reason for " + change.path());
            require(saved != null && !saved.available() && !saved.fullContent()
                    && change.note().equals(saved.note()), "restart discarded the actual unavailable reason for " + change.path());
        }
    }

    private static void immutableReplay(Path base) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt"), binary = project.resolve("sample.bin");
        Files.writeString(path, "original\n");
        Files.write(binary, new byte[] { 0, 1, 2 });
        WorkspaceChangeCapture.Snapshot first = capture(project);
        Files.writeString(path, "first result\n");
        Files.write(binary, new byte[] { 0, 1, 3 });
        Path history = base.resolve("history");
        FileChangeSupport original = collector(history, project);
        original.recordWorkspaceChanges("thread", "turn", project, first.finish(), null);
        original.completeTurn("thread", "turn");
        original.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
        HistoricalFileReview originalBinary = read(original, project, binary);
        FileChangeSupport replay = restore(history, project);
        // Simulate a duplicate completion after the original cache object was
        // discarded. Current disk contents must not replace either saved entry.
        WorkspaceChangeCapture.Snapshot later = capture(project);
        Files.writeString(path, "later unrelated contents\n");
        Files.writeString(binary, "now readable, but the original capture was binary\n");
        replay.recordWorkspaceChanges("thread", "turn", project, later.finish(), null);
        replay.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
        FileChangeSupport restored = restore(history, project);
        HistoricalFileReview review = read(restored, project, path);
        HistoricalFileReview unavailable = read(restored, project, binary);
        require(review != null && "original\n".equals(review.before()) && "first result\n".equals(review.after()),
                "duplicate capture replaced the immutable original full comparison");
        require(unavailable != null && !unavailable.available()
                && originalBinary.note().equals(unavailable.note()), "duplicate capture replaced the original unavailable reason");
    }

    private static void failedSave(Path base) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        Files.writeString(path, "before\n");
        WorkspaceChangeCapture.Snapshot baseline = capture(project);
        Files.writeString(path, "after\n");
        Path blockedHistory = base.resolve("history-is-a-file");
        Files.writeString(blockedHistory, "This path cannot contain snapshot files.");
        FileChangeSupport changes = collector(blockedHistory, project);
        changes.recordWorkspaceChanges("thread", "turn", project, baseline.finish(), null);
        changes.completeTurn("thread", "turn");
        changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
        String diagnostic = changes.collectionStatus("thread");
        System.out.println("  failed disk save: rows=" + changes.filesForTurn("thread", "turn").files().size()
                + ", diagnostic=" + diagnostic);
        require(changes.filesForTurn("thread", "turn").files().size() == 1, "disk failure erased the changed-file row");
        require(diagnostic != null && diagnostic.contains("Could not save 1 captured file comparison"),
                "disk failure was reported as a fully saved capture");
    }

    private static WorkspaceChangeCapture.Snapshot capture(Path project) {
        return WorkspaceChangeCapture.capture(List.of(project), ignored -> StandardCharsets.UTF_8);
    }

    private static FileChangeSupport collector(Path history, Path project) {
        FileChangeSupport changes = new FileChangeSupport();
        changes.setHistoryDirectory(history);
        changes.startTurn("thread", "turn", project);
        return changes;
    }

    private static FileChangeSupport restore(Path history, Path project) {
        FileChangeSupport restored = new FileChangeSupport();
        restored.setHistoryDirectory(history);
        restored.restoreTurnHistory("thread", project);
        return restored;
    }

    private static HistoricalFileReview read(FileChangeSupport changes, Path project, Path path) {
        return changes.turnReview(new HistoricalChangeReference("thread", "turn", TurnFileChanges.SUMMARY_ID,
                path.toString(), "update", path, project));
    }

    private static HistoricalReviewStore store(FileChangeSupport changes) throws Exception {
        return (HistoricalReviewStore) field(FileChangeSupport.class, "historicalReviews").get(changes);
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void run(String name, Test test) {
        try { test.run(); passed++; System.out.println("PASS " + name); }
        catch (Exception | AssertionError error) {
            failed++; System.out.println("FAIL " + name + ": " + error); error.printStackTrace(System.out);
        }
    }

    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    @FunctionalInterface private interface Test { void run() throws Exception; }
}
