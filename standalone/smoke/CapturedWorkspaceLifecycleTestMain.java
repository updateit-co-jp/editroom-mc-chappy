package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Actual coordinator capture ownership and streaming history persistence. */
public final class CapturedWorkspaceLifecycleTestMain {
    private static final int TEST_SNAPSHOT_LIMIT_MIB = 256;
    private static int passed;
    private static int failed;

    private CapturedWorkspaceLifecycleTestMain() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codex-capture-lifecycle-");
        var preferences = CodexPlugin.requireDefault().getPreferenceStore();
        String oldMode = preferences.getString(PreferenceConstants.SNAPSHOT_STORAGE_MODE);
        String oldLimit = preferences.getString(PreferenceConstants.SNAPSHOT_LIMIT_MIB);
        preferences.setValue(PreferenceConstants.SNAPSHOT_STORAGE_MODE, "disk");
        preferences.setValue(PreferenceConstants.SNAPSHOT_LIMIT_MIB,
                Integer.toString(TEST_SNAPSHOT_LIMIT_MIB));
        try {
            run("unchanged request releases its baseline", () -> unchanged(root.resolve("unchanged")));
            run("stop while baseline is pending releases it without sending commands", () -> pendingStop(root.resolve("pending-stop")));
            run("failed turn/start releases the captured baseline", () -> failedStart(root.resolve("failed-start")));
            run("exceptional baseline completes with a diagnostic instead of hanging", () -> exceptionalBaseline(root.resolve("exceptional-baseline")));
            run("missing capture identity closes temporary bytes", () -> missingIdentity(root.resolve("missing-identity")));
            run("EOF saves exact written contents then releases the baseline", () -> eof(root.resolve("eof")));
            run("history write failure retains row and diagnostic and releases baseline", () -> failedHistory(root.resolve("failed-history")));
            run("48 large comparisons stream and survive restart in a 64 MiB heap", () -> boundedHeap(root.resolve("bounded-heap")));
        } finally {
            preferences.setValue(PreferenceConstants.SNAPSHOT_STORAGE_MODE, oldMode);
            preferences.setValue(PreferenceConstants.SNAPSHOT_LIMIT_MIB, oldLimit);
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("CAPTURED WORKSPACE LIFECYCLE: " + passed + " PASS / " + failed + " FAIL");
        if (failed != 0) throw new AssertionError(failed + " captured workspace lifecycle checks failed");
    }

    private static void unchanged(Path base) throws Exception {
        Path project = fixture(base);
        Worker worker = new Worker("unchanged", true);
        try (Subject subject = new Subject(base, worker, ignored -> StandardCharsets.UTF_8)) {
            CodexTurnCoordinator.Run run = subject.start(project);
            await(() -> worker.startCalls.get() == 1, "worker start");
            WorkspaceChangeCapture.Snapshot snapshot = baseline(subject, run).get(10, TimeUnit.SECONDS);
            require(Files.isDirectory(snapshot.storageDirectory()), "baseline storage missing before completion");
            worker.finish();
            subject.finished(run);
            require(subject.changes.filesForTurn(worker.thread, worker.turn).files().isEmpty(), "unchanged project produced a row");
            released(subject, snapshot);
        }
    }

    private static void pendingStop(Path base) throws Exception {
        Path project = fixture(base);
        CountDownLatch entered = new CountDownLatch(1);
        CompletableFuture<Void> release = new CompletableFuture<>();
        Worker worker = new Worker("stop-pending", true);
        Function<Path, Charset> resolver = ignored -> {
            entered.countDown();
            release.join();
            return StandardCharsets.UTF_8;
        };
        try (Subject subject = new Subject(base, worker, resolver)) {
            CodexTurnCoordinator.Run run = subject.start(project);
            require(entered.await(5, TimeUnit.SECONDS), "baseline resolver did not start");
            CompletableFuture<WorkspaceChangeCapture.Snapshot> future = baseline(subject, run);
            subject.coordinator.stop(run);
            require(worker.startCalls.get() == 0, "a command was sent before the baseline completed");
            release.complete(null);
            WorkspaceChangeCapture.Snapshot snapshot = future.get(10, TimeUnit.SECONDS);
            subject.finished(run);
            require(worker.startCalls.get() == 0 && !run.hasStartedTurn(), "stop resurrected a delayed turn/start");
            require("before\n".equals(Files.readString(project.resolve("sample.txt"))), "stopped request changed the fixture");
            released(subject, snapshot);
        } finally { release.complete(null); }
    }

    private static void failedStart(Path base) throws Exception {
        Path project = fixture(base);
        Worker worker = new Worker("failed-start", false);
        try (Subject subject = new Subject(base, worker, ignored -> StandardCharsets.UTF_8)) {
            CodexTurnCoordinator.Run run = subject.start(project);
            await(() -> worker.startCalls.get() == 1, "turn/start was called");
            WorkspaceChangeCapture.Snapshot snapshot = baseline(subject, run).get(10, TimeUnit.SECONDS);
            require(Files.isDirectory(snapshot.storageDirectory()), "baseline not retained while start RPC is pending");
            worker.startReply.completeExceptionally(new IOException("fixture turn/start rejected"));
            subject.finished(run);
            require(!run.hasStartedTurn(), "rejected start was recorded as an actual turn");
            require(subject.changes.filesForTurn(worker.thread, worker.turn).files().isEmpty(), "rejected request produced a comparison");
            released(subject, snapshot);
        }
    }

    private static void exceptionalBaseline(Path base) throws Exception {
        Path project = fixture(base);
        Worker worker = new Worker("exceptional-baseline", true);
        try (Subject subject = new Subject(base, worker, ignored -> {
            throw new AssertionError("fixture baseline failure");
        })) {
            CodexTurnCoordinator.Run run = subject.start(project);
            require(worker.started.await(5, TimeUnit.SECONDS), "failed baseline left preparation pending");
            worker.finish();
            subject.finished(run);
            String diagnostic = subject.changes.collectionStatus(worker.thread);
            require(diagnostic != null && diagnostic.contains("fixture baseline failure"),
                    "exceptional baseline failure did not reach the collection diagnostic: " + diagnostic);
            require(subject.changes.filesForTurn(worker.thread, worker.turn).files().isEmpty(),
                    "missing before-image produced an invented comparison");
            require(captureCount(subject) == 0 && !subject.changes.collectionPending(worker.thread),
                    "exceptional baseline retained capture ownership");
        }
    }

    private static void missingIdentity(Path base) throws Exception {
        Path project = fixture(base);
        FileChangeSupport changes = new FileChangeSupport();
        for (boolean missingThread : List.of(false, true)) {
            String thread = missingThread ? null : "known-thread";
            String turn = missingThread ? "known-turn" : null;
            WorkspaceChangeCapture.Snapshot snapshot = WorkspaceChangeCapture.capture(
                    List.of(project), ignored -> StandardCharsets.UTF_8,
                    WorkspaceChangeCapture.limits(TEST_SNAPSHOT_LIMIT_MIB,
                            WorkspaceChangeCapture.StorageMode.DISK,
                            WorkspaceChangeCapture.DEFAULT_TEXT_EXTENSIONS));
            Path directory = snapshot.storageDirectory();
            require(directory != null && Files.isDirectory(directory), "identity fixture lacks actual temporary bytes");
            changes.collectionStarted(thread);
            changes.recordWorkspaceChanges(thread, turn, project, snapshot, Set.of(), null);
            require(!Files.exists(directory), "missing capture identity leaked the temporary snapshot");
            require(!changes.collectionPending(thread), "missing capture identity remained collecting");
        }
    }

    private static void eof(Path base) throws Exception {
        Path project = fixture(base);
        Worker worker = new Worker("eof", true);
        try (Subject subject = new Subject(base, worker, ignored -> StandardCharsets.UTF_8)) {
            CodexTurnCoordinator.Run run = subject.start(project);
            await(() -> worker.startCalls.get() == 1, "worker start");
            WorkspaceChangeCapture.Snapshot snapshot = baseline(subject, run).get(10, TimeUnit.SECONDS);
            Files.writeString(project.resolve("sample.txt"), "written before EOF\n");
            worker.listener.onError("fixture EOF", new IOException("fixture EOF"));
            subject.finished(run);
            exact(subject.restore(project), worker, project, project.resolve("sample.txt"), "before\n", "written before EOF\n");
            released(subject, snapshot);
        }
    }

    private static void failedHistory(Path base) throws Exception {
        Path project = fixture(base);
        Worker worker = new Worker("failed-history", true);
        try (Subject subject = new Subject(base, worker, ignored -> StandardCharsets.UTF_8)) {
            Path unavailable = base.resolve("history-is-a-file");
            Files.writeString(unavailable, "not a directory");
            subject.changes.setHistoryDirectory(unavailable);
            CodexTurnCoordinator.Run run = subject.start(project);
            await(() -> worker.startCalls.get() == 1, "worker start");
            WorkspaceChangeCapture.Snapshot snapshot = baseline(subject, run).get(10, TimeUnit.SECONDS);
            Files.writeString(project.resolve("sample.txt"), "after\n");
            worker.finish();
            subject.finished(run);
            require(subject.changes.filesForTurn(worker.thread, worker.turn).files().size() == 1, "failed history write erased the row");
            String diagnostic = subject.changes.collectionStatus(worker.thread);
            require(diagnostic != null && diagnostic.contains("Could not save 1 captured file comparison"),
                    "history write failure was not reported: " + diagnostic);
            released(subject, snapshot);
        }
    }

    private static void boundedHeap(Path base) throws Exception {
        long maximumHeap = Runtime.getRuntime().maxMemory();
        require(maximumHeap <= 70L * 1024 * 1024, "runner must constrain Java heap to 64 MiB; actual=" + maximumHeap);
        Path project = Files.createDirectories(base.resolve("project"));
        String before = "b".repeat(1024 * 1024), after = "a".repeat(1024 * 1024);
        Path bulk = Files.createDirectories(project.resolve("unchanged"));
        for (int index = 0; index < 80; index++) Files.writeString(bulk.resolve("bulk-" + index + ".txt"), before);
        Path source = Files.createDirectories(project.resolve("source"));
        ArrayList<Path> modified = new ArrayList<>();
        for (int index = 0; index < 48; index++) {
            Path path = source.resolve("changed-" + index + ".txt");
            Files.writeString(path, before);
            modified.add(path);
        }
        Worker worker = new Worker("bounded-heap", true);
        try (Subject subject = new Subject(base, worker, ignored -> StandardCharsets.UTF_8)) {
            CodexTurnCoordinator.Run run = subject.start(project);
            await(() -> worker.startCalls.get() == 1, "large baseline completed before worker start");
            WorkspaceChangeCapture.Snapshot snapshot = baseline(subject, run).get(10, TimeUnit.SECONDS);
            for (Path path : modified) Files.writeString(path, after);
            worker.finish();
            subject.finished(run);
            require(subject.changes.filesForTurn(worker.thread, worker.turn).files().size() == 48,
                    "streaming capture did not record every modified file");
            try (var saved = Files.list(subject.history)) {
                long count = saved.filter(path -> path.toString().endsWith(".snapshot")).count();
                require(count == 48, "each captured comparison must be saved once, or copies evict the originals: " + count);
            }
            FileChangeSupport restored = subject.restore(project);
            for (Path path : modified) exact(restored, worker, project, path, before, after);
            require(subject.changes.collectionStatus(worker.thread) == null,
                    "large bounded-heap capture reported an omission: " + subject.changes.collectionStatus(worker.thread));
            released(subject, snapshot);
            System.out.println("  heap limit=" + maximumHeap + ", unchanged=80 MiB, modified=48 MiB, "
                    + "before+after text=96 MiB, exact restored comparisons=48/48");
        }
    }

    private static Path fixture(Path base) throws IOException {
        Path project = Files.createDirectories(base.resolve("project"));
        Files.writeString(project.resolve("sample.txt"), "before\n");
        return project;
    }

    private static CompletableFuture<WorkspaceChangeCapture.Snapshot> baseline(Subject subject, CodexTurnCoordinator.Run run)
            throws Exception {
        Field captures = CodexFileChangeTracker.class.getDeclaredField("captures");
        captures.setAccessible(true);
        Object capture = ((Map<?, ?>) captures.get(subject.tracker)).get(run);
        require(capture != null, "actual tracker did not register the capture");
        Field baseline = capture.getClass().getDeclaredField("baseline");
        baseline.setAccessible(true);
        CompletableFuture<?> future = (CompletableFuture<?>) baseline.get(capture);
        return future.thenApply(value -> (WorkspaceChangeCapture.Snapshot) value);
    }

    private static void released(Subject subject, WorkspaceChangeCapture.Snapshot snapshot) throws Exception {
        Path directory = snapshot.storageDirectory();
        require(directory != null && !Files.exists(directory), "temporary baseline survived request completion: " + directory);
        snapshot.close();
        require(!Files.exists(directory), "closing a consumed snapshot recreated its temporary storage");
        require(captureCount(subject) == 0, "completed tracker retained capture ownership");
        require(!subject.changes.collectionPending(subject.worker.thread), "completed tracker remained collecting");
    }

    private static int captureCount(Subject subject) throws Exception {
        Field captures = CodexFileChangeTracker.class.getDeclaredField("captures");
        captures.setAccessible(true);
        return ((Map<?, ?>) captures.get(subject.tracker)).size();
    }

    private static void exact(FileChangeSupport changes, Worker worker, Path project, Path path, String before, String after) {
        HistoricalFileReview review = changes.turnReview(new HistoricalChangeReference(worker.thread, worker.turn,
                TurnFileChanges.SUMMARY_ID, path.toString(), "update", path, project));
        require(review != null && review.available() && review.fullContent(), "saved comparison unavailable: " + path);
        require(before.equals(review.before()) && after.equals(review.after()), "saved endpoints differ: " + path);
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private static void await(BooleanSupplier condition, String description) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        require(condition.getAsBoolean(), "Timed out: " + description);
    }
    private static void run(String name, Test test) {
        try { test.run(); passed++; System.out.println("PASS " + name); }
        catch (Exception | AssertionError failure) {
            failed++; System.out.println("FAIL " + name + ": " + failure); failure.printStackTrace(System.out);
        }
    }
    @FunctionalInterface private interface Test { void run() throws Exception; }

    private static final class Subject implements AutoCloseable {
        final FileChangeSupport changes = new FileChangeSupport();
        final CodexTurnCoordinator coordinator;
        final CodexFileChangeTracker tracker;
        final Worker worker;
        final Path history;

        Subject(Path base, Worker worker, Function<Path, Charset> charset) {
            this.worker = worker;
            history = base.resolve("history");
            changes.setHistoryDirectory(history);
            coordinator = new CodexTurnCoordinator(ignored -> worker);
            tracker = new CodexFileChangeTracker(changes, charset);
            coordinator.addObserver(tracker);
        }
        CodexTurnCoordinator.Run start(Path project) {
            ProjectScope scope = new ProjectScope(project,
                    List.of(new ProjectScope.ProjectRoot("fixture", project)), true);
            CodexTurnCoordinator.Submission submission = new CodexTurnCoordinator.Submission(null, "Fixture", "Fixture",
                    "Fixture", project, scope, "fixture", "high", "agent", null, "fixture", List.of(), List.of());
            CodexTurnCoordinator.Run run = coordinator.submit(submission, 1);
            coordinator.start(run);
            return run;
        }
        void finished(CodexTurnCoordinator.Run run) throws Exception {
            await(() -> !run.busy(), "request completion including streamed capture");
            coordinator.pendingCompletions().get(60, TimeUnit.SECONDS);
            changes.pendingHistoryWrites().get(30, TimeUnit.SECONDS);
        }
        FileChangeSupport restore(Path project) {
            FileChangeSupport restored = new FileChangeSupport();
            restored.setHistoryDirectory(history);
            restored.restoreTurnHistory(worker.thread, project);
            return restored;
        }
        @Override public void close() {
            coordinator.close();
            coordinator.pendingCompletions().orTimeout(35, TimeUnit.SECONDS).join();
        }
    }

    private static final class Worker implements CodexTurnCoordinator.Worker {
        final String thread;
        final String turn;
        final boolean acknowledge;
        final AtomicInteger startCalls = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CompletableFuture<Map<String, Object>> startReply = new CompletableFuture<>();
        CodexUiService.Listener listener;

        Worker(String id, boolean acknowledge) { thread = "thread-" + id; turn = "turn-" + id; this.acknowledge = acknowledge; }
        @Override public void addListener(CodexUiService.Listener value) { listener = value; }
        @Override public CompletableFuture<Void> connect() { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
                List<Map<String, Object>> tools, ProjectScope scope, String tier) {
            return CompletableFuture.completedFuture(new ThreadSession(ThreadSnapshot.fromMap(
                    Map.of("id", thread, "cwd", cwd.toString(), "turns", List.of())), "fixture", "fixture", "high"));
        }
        @Override public CompletableFuture<ThreadSession> resumeThreadSession(String id, String model, ProjectScope scope) {
            return startThreadSession(scope.workspaceRoot(), model, List.of(), scope, null);
        }
        @Override public CompletableFuture<Map<String, Object>> startTurn(String id, String text, Path cwd,
                String model, String effort, String mode, ProjectScope scope, String tier) {
            startCalls.incrementAndGet();
            if (acknowledge) {
                emit("turn/started", Map.of("turn", Map.of("id", turn, "status", "inProgress", "items", List.of())));
                startReply.complete(Map.of("turn", Map.of("id", turn)));
            }
            started.countDown();
            return startReply;
        }
        @Override public CompletableFuture<Map<String, Object>> interrupt(String id, String turnId) {
            finish(); return CompletableFuture.completedFuture(Map.of());
        }
        @Override public CompletableFuture<ThreadSnapshot> readThread(String id) {
            return CompletableFuture.completedFuture(ThreadSnapshot.fromMap(Map.of("id", thread, "turns", List.of())));
        }
        void finish() { emit("turn/completed", Map.of("turn", Map.of("id", turn, "status", "completed", "items", List.of()))); }
        void emit(String method, Map<String, Object> params) {
            Map<String, Object> owned = new LinkedHashMap<>(params);
            owned.put("threadId", thread); owned.put("turnId", turn); listener.onNotification(method, owned);
        }
        @Override public void close() { }
    }
}
