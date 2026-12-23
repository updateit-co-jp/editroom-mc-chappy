package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Real coordinator + collection + durable comparisons, with no native View. */
public final class ChangeTrackingLifecycleTestMain {
    private ChangeTrackingLifecycleTestMain() { }

    public static void main(String[] args) throws Exception {
        boolean baseline = args.length > 0 && "--baseline".equals(args[0]);
        Path cwd = Files.createTempDirectory("codex-tracker-lifetime-");
        try {
            closedViewCollectsUntruncatedChanges(cwd, baseline);
            if (!baseline) {
                interruptionPersistsCollectedChanges(cwd);
                optionalTurnStartedStillCapturesCompleteSequence(cwd);
                failureBeforeStartResponsePreservesKnownTurn(cwd);
                acceptedAggregateSurvivesConcurrentFailure(cwd);
                liveCwdSurvivesConcurrentHistoryEviction(cwd, false);
                liveCwdSurvivesConcurrentHistoryEviction(cwd, true);
            }
        } finally {
            try (var paths = Files.walk(cwd)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        if (!baseline) System.out.println("PLUGIN-LIFETIME CHANGE COLLECTION / CLOSED VIEW / INTERRUPT PERSISTENCE PASSED");
    }

    private static void liveCwdSurvivesConcurrentHistoryEviction(Path cwd, boolean aggregate) throws Exception {
        Path directory = Files.createDirectories(cwd.resolve(aggregate ? "cwd-aggregate" : "cwd-item"));
        Path expected = directory.resolve("sample.txt");
        FileChangeSupport changes = new FileChangeSupport();
        changes.setHistoryDirectory(directory.resolve("cache"));
        FakeWorker worker = new FakeWorker("active-cwd-81");
        CodexTurnCoordinator coordinator = new CodexTurnCoordinator(scope -> worker);
        try {
            attachTracker(coordinator, changes);
            CodexTurnCoordinator.Run run = start(coordinator, worker, directory);
            worker.emit("turn/started", Map.of("turn", Map.of("id", "turn-one")));
            worker.emit("item/completed", Map.of("item", Map.of("id", "first", "type", "fileChange",
                    "changes", List.of(Map.of("path", "sample.txt", "kind", Map.of("type", "update"),
                    "diff", "@@ -1 +1 @@\n-before\n+middle\n")))));
            var field = FileChangeSupport.class.getDeclaredField("turnHistory");
            field.setAccessible(true);
            Object history = field.get(changes);
            Thread notification = new Thread(() -> {
                if (aggregate) worker.emit("turn/diff/updated", Map.of("threadId", worker.id, "turnId", run.turnId(),
                        "diff", "--- a/sample.txt\n+++ b/sample.txt\n@@ -1 +1 @@\n-before\n+after\n"));
                else worker.emit("item/completed", Map.of("item", Map.of("id", "second", "type", "fileChange",
                        "changes", List.of(Map.of("path", "sample.txt", "kind", Map.of("type", "update"),
                        "diff", "@@ -1 +1 @@\n-middle\n+after\n")))));
            }, "cwd-eviction-notification");
            boolean evicted;
            // Hold the real history monitor: the tracker restores cwd first,
            // then blocks at started while unrelated empty histories can load.
            synchronized (history) {
                notification.start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (notification.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.yield();
                require(notification.getState() == Thread.State.BLOCKED, "tracker must reach the real history lock");
                for (int index = 0; index < 64; index++) {
                    changes.acceptHistoryTurns("other-" + index, directory.resolve("other"), List.of());
                }
                evicted = changes.cwd(worker.id, null) == null;
                List<Map<String, Object>> prefix = List.of(Map.of("id", run.turnId(), "status", "inProgress",
                        "items", List.of(Map.of("id", "first", "type", "fileChange", "status", "completed",
                                "changes", List.of(Map.of("path", "sample.txt", "kind", Map.of("type", "update"),
                                        "diff", "@@ -1 +1 @@\n-before\n+middle\n"))))));
                Path olderCwd = directory.resolve("older-thread-cwd");
                changes.acceptHistoryTurns(worker.id, olderCwd, prefix);
                FileChangeSupport.HistoryBuilder builder = new FileChangeSupport.HistoryBuilder(olderCwd);
                builder.appendPage(prefix);
                changes.completeHistoryLoad(worker.id, builder);
                require(changes.reference(worker.id, run.turnId(), jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                        new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("sample.txt", "update"), null)
                        .resolvedPath().equals(expected), "older thread cwd must not overwrite the active submission cwd");
            }
            notification.join(5000);
            require(!notification.isAlive() && evicted, "fixture must evict cwd during an original tracked event");
            changes.completeTurn(worker.id, run.turnId());
            changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
            var files = changes.filesForTurn(worker.id, run.turnId()).files();
            require(files.size() == 1 && files.get(0).path().equals(expected.toString()),
                    "cwd eviction must not split a relative file into two absolute paths: " + files);
            FileChangeSupport restarted = new FileChangeSupport();
            restarted.setHistoryDirectory(directory.resolve("cache"));
            restarted.restoreTurnHistory(worker.id, directory);
            HistoricalFileReview review = restarted.turnReview(new HistoricalChangeReference(worker.id, run.turnId(),
                    jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, "sample.txt", "update", expected, directory));
            require(review != null && review.available() && review.before().contains("before") && review.after().contains("after"),
                    "the exact request cwd and both real endpoints must survive restart");
            System.out.println("Live " + (aggregate ? "aggregate" : "item")
                    + " during concurrent cwd-cache eviction: paths=1, original endpoints=true, restart=true");
        } finally {
            coordinator.close();
            awaitFinalCollection(coordinator);
            changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
        }
    }

    private static void closedViewCollectsUntruncatedChanges(Path cwd, boolean baseline) throws Exception {
        Path history = cwd.resolve("completed-history");
        FileChangeSupport shared = new FileChangeSupport();
        shared.setHistoryDirectory(history);
        FakeWorker worker = new FakeWorker("closed-view");
        try (CodexTurnCoordinator coordinator = new CodexTurnCoordinator(scope -> worker)) {
            if (!baseline) attachTracker(coordinator, shared);
            // Visual observers are detachable; the worker and its data collector survive.
            EmptyView visible = new EmptyView();
            coordinator.addObserver(visible);
            CodexTurnCoordinator.Run run = start(coordinator, worker, cwd);
            coordinator.removeObserver(visible);
            worker.emit("turn/started", Map.of("turn", Map.of("id", "turn-one")));
            String before = "before-" + "x".repeat(30_000);
            String after = "after-" + "y".repeat(30_000);
            worker.emit("turn/diff/updated", Map.of("diff",
                    "--- a/closed.txt\n+++ b/closed.txt\n@@ -1 +1 @@\n-" + before + "\n+" + after + "\n"));
            worker.emit("turn/completed", Map.of("turn", Map.of("id", "turn-one", "status", "completed", "items", List.of())));
            awaitFinalCollection(coordinator);
            shared.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
            FileChangeSupport reopened = baseline ? new FileChangeSupport() : shared;
            int rows = reopened.reviewsForThread(worker.id).size();
            FileChangeSupport restarted = new FileChangeSupport();
            restarted.setHistoryDirectory(history);
            restarted.restoreTurnHistory(worker.id, cwd);
            int persisted = restarted.filesForTurn(worker.id, "turn-one").files().size();
            System.out.println((baseline ? "0.15.1 BASELINE" : "0.15.4 FIXED")
                    + " closed View: rows=" + rows + ", restart rows=" + persisted
                    + ", worker completed=" + !run.busy() + ", replay abbreviated=" + run.replay().abbreviated());
            if (baseline) {
                require(rows == 0 && persisted == 0, "baseline must reproduce lost data");
                return;
            }
            require(!run.busy() && worker.closed, "closing a View must not prevent completion");
            require(run.replay().abbreviated(), "fixture must exceed bounded replay length");
            require(rows == 1 && persisted == 1, "reopened View and restarted session must retain changes");
            HistoricalFileReview review = restarted.turnReview(new HistoricalChangeReference(
                    worker.id, "turn-one", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                    "closed.txt", "update", cwd.resolve("closed.txt"), cwd));
            require(review != null && review.available() && review.before().contains(before)
                    && review.after().contains(after), "comparison must retain the original event, not clipped replay");
        }
    }

    private static void interruptionPersistsCollectedChanges(Path cwd) throws Exception {
        Path history = cwd.resolve("interrupted-history");
        FileChangeSupport changes = new FileChangeSupport();
        changes.setHistoryDirectory(history);
        FakeWorker worker = new FakeWorker("interrupted-view");
        CodexTurnCoordinator coordinator = new CodexTurnCoordinator(scope -> worker);
        attachTracker(coordinator, changes);
        start(coordinator, worker, cwd);
        // No turn/started or turn/completed: a process interruption still preserves its edits.
        worker.emit("turn/diff/updated", Map.of("diff",
                "--- a/stopped.txt\n+++ b/stopped.txt\n@@ -1 +1 @@\n-old\n+saved\n"));
        coordinator.close();
        awaitFinalCollection(coordinator);
        changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
        FileChangeSupport restarted = new FileChangeSupport();
        restarted.setHistoryDirectory(history);
        restarted.restoreTurnHistory(worker.id, cwd);
        require(restarted.filesForTurn(worker.id, "turn-one").files().size() == 1,
                "process termination without a completion event must save known changes");
    }

    private static void attachTracker(CodexTurnCoordinator coordinator, FileChangeSupport changes) throws Exception {
        // Reflection permits the identical probe to run against a pre-tracker release.
        Class<?> type = Class.forName("jp.updateit.editroom.mcchappy.ui.CodexFileChangeTracker");
        coordinator.addObserver((CodexTurnCoordinator.Observer)
                type.getDeclaredConstructor(FileChangeSupport.class).newInstance(changes));
    }

    private static void acceptedAggregateSurvivesConcurrentFailure(Path cwd) throws Exception {
        Path history = cwd.resolve("accepted-aggregate-history");
        FileChangeSupport changes = new FileChangeSupport();
        changes.setHistoryDirectory(history);
        FakeWorker worker = new FakeWorker("accepted-aggregate");
        CountDownLatch accepted = new CountDownLatch(1), resume = new CountDownLatch(1);
        try (CodexTurnCoordinator coordinator = new CodexTurnCoordinator(scope -> worker)) {
            // Pause an actually accepted event before its tracker observer runs.
            // An independent process failure then wins the completion race.
            coordinator.addObserver(new EmptyView() {
                @Override public void onRunNotification(CodexTurnCoordinator.Run run,
                        String method, Map<String, Object> params) {
                    if (!"turn/diff/updated".equals(method)) return;
                    accepted.countDown();
                    try {
                        if (!resume.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("race barrier timed out");
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(error);
                    }
                }
            });
            attachTracker(coordinator, changes);
            CodexTurnCoordinator.Run run = start(coordinator, worker, cwd);
            CompletableFuture<Void> notification = CompletableFuture.runAsync(() -> worker.emit(
                    "turn/diff/updated", Map.of("threadId", worker.id, "turnId", run.turnId(), "diff",
                            "--- a/raced.txt\n+++ b/raced.txt\n@@ -1 +1 @@\n-before\n+after\n")));
            require(accepted.await(5, TimeUnit.SECONDS) && run.busy(),
                    "the original notification must have been accepted before the failure");
            worker.listener.onError("raced process exit", new java.io.IOException("raced process exit"));
            resume.countDown();
            notification.get(5, TimeUnit.SECONDS);
            awaitFinalCollection(coordinator);
            changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
            FileChangeSupport restarted = new FileChangeSupport();
            restarted.setHistoryDirectory(history);
            restarted.restoreTurnHistory(worker.id, cwd);
            HistoricalFileReview review = restarted.turnReview(new HistoricalChangeReference(
                    worker.id, run.turnId(), jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                    "raced.txt", "update", cwd.resolve("raced.txt"), cwd));
            require(restarted.filesForTurn(worker.id, run.turnId()).files().size() == 1,
                    "an accepted aggregate cannot be discarded by concurrent completion");
            require(review != null && review.available() && review.before().contains("before")
                    && review.after().contains("after"), "accepted aggregate comparison must survive restart");
            System.out.println("Aggregate accepted before concurrent failure: persisted rows=1, compare=true");
        } finally {
            resume.countDown();
        }
    }

    private static void failureBeforeStartResponsePreservesKnownTurn(Path cwd) throws Exception {
        Path history = cwd.resolve("early-failure-history");
        FileChangeSupport changes = new FileChangeSupport();
        changes.setHistoryDirectory(history);
        FakeWorker worker = new FakeWorker("early-failure");
        worker.startResponse = new CompletableFuture<>();
        try (CodexTurnCoordinator coordinator = new CodexTurnCoordinator(scope -> worker)) {
            attachTracker(coordinator, changes);
            CodexTurnCoordinator.Run run = start(coordinator, worker, cwd);
            require(run.turnId() == null, "fixture must withhold turn/start response and turn/started");
            worker.emit("item/completed", Map.of("turnId", "early-turn", "item", Map.of(
                    "id", "early-item", "type", "fileChange", "changes", List.of(Map.of(
                            "path", "early.txt", "kind", Map.of("type", "add"), "diff", "saved early\n")))));
            worker.listener.onError("fixture process exited", new java.io.IOException("fixture process exited"));
            require("early-turn".equals(run.turnId()) && run.hasStartedTurn(),
                    "failed work must retain its real turn ID for the per-request result group");
            awaitFinalCollection(coordinator);
            changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
            FileChangeSupport restarted = new FileChangeSupport();
            restarted.setHistoryDirectory(history);
            restarted.restoreTurnHistory(worker.id, cwd);
            int persisted = restarted.filesForTurn(worker.id, "early-turn").files().size();
            System.out.println("Process failure before turn/start response: persisted rows=" + persisted);
            require(persisted == 1,
                    "a turn identified by live items must persist even when the start response never arrives");
        }
    }

    private static void optionalTurnStartedStillCapturesCompleteSequence(Path cwd) throws Exception {
        Path history = cwd.resolve("optional-start-history");
        FileChangeSupport changes = new FileChangeSupport();
        changes.setHistoryDirectory(history);
        FakeWorker worker = new FakeWorker("optional-start");
        try (CodexTurnCoordinator coordinator = new CodexTurnCoordinator(scope -> worker)) {
            attachTracker(coordinator, changes);
            start(coordinator, worker, cwd);
            // The RPC response supplied turn-one, but no turn/started event was sent.
            worker.emit("item/completed", Map.of("item", Map.of("id", "item-one", "type", "fileChange",
                    "changes", List.of(Map.of("path", "no-start.txt", "kind", Map.of("type", "update"),
                            "diff", "--- a/no-start.txt\n+++ b/no-start.txt\n@@ -1 +1 @@\n-old\n+saved\n")))));
            worker.emit("turn/completed", Map.of("turn", Map.of("id", "turn-one", "status", "completed")));
            awaitFinalCollection(coordinator);
            changes.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
            FileChangeSupport restarted = new FileChangeSupport();
            restarted.setHistoryDirectory(history);
            restarted.restoreTurnHistory(worker.id, cwd);
            HistoricalFileReview review = restarted.turnReview(new HistoricalChangeReference(
                    worker.id, "turn-one", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                    "no-start.txt", "update", cwd.resolve("no-start.txt"), cwd));
            require(review != null && review.available() && review.before().contains("old")
                    && review.after().contains("saved"),
                    "optional turn/started must not leave an actually complete live sequence unavailable");
        }
    }

    private static CodexTurnCoordinator.Run start(CodexTurnCoordinator coordinator, FakeWorker worker,
            Path cwd) throws Exception {
        // This suite verifies retention of original protocol notifications for
        // historical/nonexistent files. Keep their cwd-relative paths outside
        // the empty captured project, so actual disk snapshots cannot replace
        // the event contents or mask a lost-event regression. The shell suite
        // separately verifies real writes inside selected project roots.
        Path capturedProject = Files.createDirectories(cwd.resolve("empty-captured-project"));
        ProjectScope scope = new ProjectScope(cwd,
                List.of(new ProjectScope.ProjectRoot("empty-capture", capturedProject)), true);
        CodexTurnCoordinator.Run run = coordinator.submit(new CodexTurnCoordinator.Submission(
                null, "edit", "edit", "edit", cwd, scope, "fixture", "high", "default", null,
                "test", List.of(), List.of()), 1);
        coordinator.start(run);
        require(worker.startCalled.await(5, TimeUnit.SECONDS),
                "fixture notifications must follow the actual worker.startTurn invocation");
        if (worker.startResponse == null) {
            // The normal fixture returns an immediate response. Wait for its
            // coordinator callback, but leave the early-failure fixture's
            // deliberately pending RPC response untouched.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (run.turnId() == null && run.busy() && System.nanoTime() < deadline) Thread.sleep(1);
            require("turn-one".equals(run.turnId()), "coordinator must consume the immediate start response");
        }
        return run;
    }

    private static void awaitFinalCollection(CodexTurnCoordinator coordinator) throws Exception {
        try {
            // Older releases finish synchronously. Keep the same probe runnable
            // against v0.15.1 while awaiting the new durable collection gate.
            var method = CodexTurnCoordinator.class.getDeclaredMethod("pendingCompletions");
            method.setAccessible(true);
            ((CompletableFuture<?>) method.invoke(coordinator)).get(5, TimeUnit.SECONDS);
        } catch (NoSuchMethodException legacy) { }
    }

    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    private static class EmptyView implements CodexTurnCoordinator.Observer {
        @Override public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) { }
        @Override public void onRunNotification(CodexTurnCoordinator.Run run, String method, Map<String, Object> params) { }
        @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) { }
        @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
        @Override public CompletableFuture<Object> onRunServerRequest(CodexTurnCoordinator.Run run, ServerRequest request) { return null; }
    }

    private static final class FakeWorker implements CodexTurnCoordinator.Worker {
        private final String id;
        private final CountDownLatch startCalled = new CountDownLatch(1);
        private CodexUiService.Listener listener;
        private boolean closed;
        private CompletableFuture<Map<String, Object>> startResponse;
        FakeWorker(String id) { this.id = id; }
        @Override public void addListener(CodexUiService.Listener value) { listener = value; }
        @Override public CompletableFuture<Void> connect() { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
                List<Map<String, Object>> tools, ProjectScope scope, String tier) {
            return CompletableFuture.completedFuture(new ThreadSession(
                    ThreadSnapshot.fromMap(Map.of("id", id, "turns", List.of())), "fixture", "fixture", "high"));
        }
        @Override public CompletableFuture<ThreadSession> resumeThreadSession(String threadId, String model, ProjectScope scope) {
            return startThreadSession(scope.workspaceRoot(), model, List.of(), scope, null);
        }
        @Override public CompletableFuture<Map<String, Object>> startTurn(String threadId, String text,
                Path cwd, String model, String effort, String mode, ProjectScope scope, String tier) {
            startCalled.countDown();
            return startResponse == null
                    ? CompletableFuture.completedFuture(Map.of("turn", Map.of("id", "turn-one"))) : startResponse;
        }
        @Override public CompletableFuture<Map<String, Object>> interrupt(String threadId, String turnId) {
            return CompletableFuture.completedFuture(Map.of());
        }
        @Override public CompletableFuture<ThreadSnapshot> readThread(String threadId) {
            return CompletableFuture.completedFuture(ThreadSnapshot.fromMap(Map.of("id", id, "turns", List.of())));
        }
        void emit(String method, Map<String, Object> params) { listener.onNotification(method, params); }
        @Override public void close() { closed = true; }
    }
}
