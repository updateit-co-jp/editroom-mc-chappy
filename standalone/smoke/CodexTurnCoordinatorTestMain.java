package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** No real Codex executable is launched by these deterministic concurrency tests. */
public final class CodexTurnCoordinatorTestMain {
    private static final Path CWD = Path.of(".").toAbsolutePath().normalize();
    private static final ProjectScope SCOPE = new ProjectScope(CWD,
            List.of(new ProjectScope.ProjectRoot("test", CWD)), true);

    private CodexTurnCoordinatorTestMain() { }

    public static void main(String[] args) {
        parallelAndLifecycle();
        stopDuringThreadStart();
        stopDuringTurnStart();
        stopDuringActiveTurn();
        stopDeadlineClosesStalledWorker();
        interruptFailureClosesStalledWorker();
        failedStartRetainsDraft();
        manualCompactionUsesThreadRpcAndPreservesOtherRuns();
        compactionCapacityDoesNotCreateContinuationTurn();
        backgroundApprovalAwaitsSelection();
        detachedUiCannotApproveOldRequest();
        failedCodexTurnIsReported();
        invalidTerminalStatusFailsClosed();
        finalAnswerPreventsAutomaticCapacityReplay();
        capacityFailureClassification();
        capacityRetryContinuesSameThread();
        steeringUsesActiveTurnWithoutRestart();
        liveSettingsApplyOnlyToActiveTurnAndRetry();
        capacityRetryExhaustionPauses();
        capacityWithToolActivityPauses();
        stopCapacityBackoffPreventsRetry();
        capacityFailureDoesNotHaltOtherWorkers();
        backgroundReplaySurvivesCompletion();
        observerFailureCannotStopWork();
        sessionHistoryIsCreationBasedAndSurvivesTrimming();
        closeResolvesPendingRequests();
        serverResolvedRequestDoesNotStayWaiting();
        System.out.println("BACKGROUND TURN COORDINATOR TEST PASSED");
    }

    private static CodexTurnCoordinator.Submission input(String title) {
        return new CodexTurnCoordinator.Submission(null, title, title,
                SCOPE.augment(title), CWD, SCOPE, "gpt-test", "high", "default", null,
                "test-config", List.of(), List.of());
    }

    private static void parallelAndLifecycle() {
        ArrayList<FakeWorker> workers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> {
            FakeWorker worker = new FakeWorker("parallel-" + workers.size());
            workers.add(worker);
            return worker;
        });
        CodexTurnCoordinator.Run a = manager.submit(input("A"), 3);
        CodexTurnCoordinator.Run b = manager.submit(input("B"), 3);
        CodexTurnCoordinator.Run c = manager.submit(input("C"), 3);
        manager.start(a);
        manager.start(b);
        manager.start(c);
        require(manager.runningCount() == 3, "three concurrent slots must be occupied");
        require(workers.size() == 3 && workers.get(0) != workers.get(1)
                && workers.get(1) != workers.get(2), "each run needs a distinct worker process");
        boolean rejected = false;
        try {
            manager.submit(input("Rejected"), 3);
        } catch (IllegalStateException correct) {
            rejected = true;
        }
        require(rejected && manager.runningCount() == 3,
                "the fourth run must be refused without reserving a slot");
        require(manager.runningForThread("parallel-0") == a,
                "an active thread must be discoverable when the UI navigates elsewhere");
        workers.get(0).completed();
        require(!a.busy() && manager.runningCount() == 2,
                "completion must release exactly one slot");
        CodexTurnCoordinator.Run d = manager.submit(input("D"), 3);
        manager.start(d);
        require(manager.runningCount() == 3 && d.busy(), "released slots must be reusable");
        // A View may be closed while workers B, C, D continue running.
        workers.get(1).completed();
        workers.get(2).completed();
        workers.get(3).completed();
        require(manager.runningCount() == 0, "detached workers must finish normally");
        require(b.state() == CodexTurnCoordinator.State.COMPLETED
                && c.state() == CodexTurnCoordinator.State.COMPLETED,
                "switching to New must never cancel existing turns");
        require(workers.stream().allMatch(worker -> worker.closed),
                "worker resources must close after completed turns");
        manager.close();
    }

    private static void stopDuringThreadStart() {
        FakeWorker worker = new FakeWorker("slow-thread");
        worker.threadHandshake = new CompletableFuture<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        CodexTurnCoordinator.Run run = manager.submit(input("cancel before thread ready"), 1);
        manager.start(run);
        manager.stop(run);
        require(run.state() == CodexTurnCoordinator.State.STOPPED && worker.closed,
                "stop must immediately close the pending process without waiting for a thread ID");
        worker.threadHandshake.complete(worker.session());
        require(run.state() == CodexTurnCoordinator.State.STOPPED
                && worker.startTurnCalls == 0 && manager.runningCount() == 0,
                "a late start handshake must never resurrect a stopped turn");
        manager.close();
    }

    private static void stopDuringTurnStart() {
        FakeWorker worker = new FakeWorker("slow-turn");
        worker.turnHandshake = new CompletableFuture<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        CodexTurnCoordinator.Run run = manager.submit(input("cancel before turn id"), 1);
        manager.start(run);
        require(run.turnId() == null, "test expects an outstanding turn-start handshake");
        manager.stop(run);
        require(worker.interruptCalls == 0 && worker.closed
                && run.state() == CodexTurnCoordinator.State.STOPPED,
                "stopping a pending turn/start must close only its dedicated process");
        worker.emit("turn/started", Map.of("threadId", "slow-turn", "turn", Map.of("id", "turn-one")));
        worker.turnHandshake.complete(Map.of("turn", Map.of("id", "turn-one")));
        require(worker.interruptCalls == 0 && manager.runningCount() == 0,
                "late turn/started must not resurrect a cancelled process");
        manager.close();
    }

    private static void stopDuringActiveTurn() {
        FakeWorker worker = new FakeWorker("active-turn");
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        CodexTurnCoordinator.Run run = manager.submit(input("stop with turn ID"), 3);
        manager.start(run);
        require(run.turnId() != null && manager.runningCount() == 1,
                "active turn ID must be obtained");
        manager.stop(run);
        require(worker.interruptCalls == 1 && run.state() == CodexTurnCoordinator.State.STOPPING,
                "running turn must use RPC interrupt and wait for its completion");
        worker.completed();
        require(run.state() == CodexTurnCoordinator.State.STOPPED
                && manager.runningCount() == 0,
                "interrupted running turn must finish and release its slot");
        manager.close();
    }

    private static void stopDeadlineClosesStalledWorker() {
        FakeWorker worker = new FakeWorker("hung-interrupt");
        ArrayList<Runnable> deadlines = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (millis, task) -> { throw new AssertionError("Unexpected capacity retry"); },
                (millis, task) -> {
                    require(millis == 10_000L, "Stop must have a bounded grace period");
                    deadlines.add(task);
                });
        CodexTurnCoordinator.Run run = manager.submit(input("stop hung worker"), 1);
        manager.start(run);
        manager.stop(run);
        require(run.state() == CodexTurnCoordinator.State.STOPPING
                && worker.interruptCalls == 1 && deadlines.size() == 1,
                "An active Run must request interruption before hard stop");
        deadlines.get(0).run();
        require(!run.busy() && worker.closed && manager.runningCount() == 0
                && run.state() == CodexTurnCoordinator.State.STOPPED,
                "Missing completion MUST NOT hold an execution slot forever");
        deadlines.get(0).run();
        require(manager.runningCount() == 0, "Escalation must be idempotent");
        manager.close();
    }

    private static void interruptFailureClosesStalledWorker() {
        FakeWorker worker = new FakeWorker("rejected-interrupt");
        worker.interruptResponse = CompletableFuture.failedFuture(
                new IllegalStateException("RPC failed"));
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        CodexTurnCoordinator.Run run = manager.submit(input("interrupt rejected"), 1);
        manager.start(run);
        manager.stop(run);
        require(run.state() == CodexTurnCoordinator.State.STOPPED
                && worker.closed && manager.runningCount() == 0,
                "Failed interrupt RPC MUST force-close the dedicated process");
        manager.close();
    }

    private static void failedStartRetainsDraft() {
        FakeWorker worker = new FakeWorker("failed");
        worker.threadHandshake = CompletableFuture.failedFuture(
                new IllegalStateException("server unavailable"));
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        CodexTurnCoordinator.Submission draft = new CodexTurnCoordinator.Submission(null,
                "This exact prompt must survive", "This exact prompt must survive",
                "This exact prompt must survive\n\nattachment contents", CWD, SCOPE,
                "gpt-test", "high", "default", null, "test-config", List.of(),
                List.of(new CodexTurnCoordinator.DraftAttachment("logs", "attachment contents", CWD)));
        CodexTurnCoordinator.Run run = manager.submit(draft, 1);
        manager.start(run);
        require(run.state() == CodexTurnCoordinator.State.FAILED && manager.runningCount() == 0,
                "failed startup must release a capacity slot");
        require(manager.recentRuns().contains(run)
                && "This exact prompt must survive".equals(run.submission().rawInstruction())
                && run.submission().attachments().size() == 1
                && "attachment contents".equals(run.submission().attachments().get(0).content()),
                "failed startup must retain a local, selectable thread draft");
        manager.close();
    }

    private static void backgroundApprovalAwaitsSelection() {
        ArrayList<FakeWorker> workers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> {
            FakeWorker worker = new FakeWorker("thread-" + workers.size());
            workers.add(worker);
            return worker;
        });
        var selected = new java.util.concurrent.atomic.AtomicReference<CodexTurnCoordinator.Run>();
        manager.addObserver(new CodexTurnCoordinator.Observer() {
            @Override public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) { }
            @Override public void onRunNotification(CodexTurnCoordinator.Run run,
                    String method, Map<String, Object> params) { }
            @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) { }
            @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
            @Override public CompletableFuture<Object> onRunServerRequest(CodexTurnCoordinator.Run run,
                    ServerRequest request) {
                return selected.get() == run
                        ? CompletableFuture.completedFuture(Map.of("decision", "accept")) : null;
            }
        });
        CodexTurnCoordinator.Run first = manager.submit(input("first"), 3);
        selected.set(first);
        manager.start(first);
        // Equivalent to 'New' + Send without touching the first worker.
        CodexTurnCoordinator.Run second = manager.submit(input("second"), 3);
        selected.set(second);
        manager.start(second);
        require(workers.get(0) != workers.get(1) && manager.runningCount() == 2,
                "New must start a second worker without terminating the first");
        CompletableFuture<Object> approval = workers.get(0).request(new ServerRequest(7,
                "item/commandExecution/requestApproval", Map.of("threadId", first.threadId())));
        require(!approval.isDone() && first.needsUserInput() && first.busy(),
                "a background approval must be queued, never implicitly declined");
        require(!second.needsUserInput() && second.busy(),
                "another thread's approval must not suspend the foreground worker");
        selected.set(first);
        manager.deliverPendingRequests(first);
        require(approval.join().equals(Map.of("decision", "accept")) && !first.needsUserInput(),
                "reopening the background thread must deliver its real decision");
        require(manager.runningCount() == 2 && workers.stream().noneMatch(worker -> worker.closed),
                "answering a pending request must not close either worker");
        workers.get(0).completed();
        workers.get(1).completed();
        require(manager.runningCount() == 0, "each worker must complete independently");
        manager.close();
    }

    private static void detachedUiCannotApproveOldRequest() {
        FakeWorker worker = new FakeWorker("thread-ui-race");
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        var onScreen = new java.util.concurrent.atomic.AtomicBoolean(true);
        var oldDialog = new CompletableFuture<Object>();
        manager.addObserver(new CodexTurnCoordinator.Observer() {
            @Override public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) { }
            @Override public void onRunNotification(CodexTurnCoordinator.Run run,
                    String method, Map<String, Object> params) { }
            @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) { }
            @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
            @Override public CompletableFuture<Object> onRunServerRequest(CodexTurnCoordinator.Run run,
                    ServerRequest request) {
                return onScreen.get() ? oldDialog : null;
            }
        });
        CodexTurnCoordinator.Run run = manager.submit(input("protect slow UI callback"), 3);
        manager.start(run);
        ServerRequest request = new ServerRequest(8, "item/fileChange/requestApproval", Map.of());
        CompletableFuture<Object> result = worker.request(request);
        require(!result.isDone(), "selection must remain able to answer");
        onScreen.set(false);
        manager.deferPendingRequest(run, request);
        oldDialog.complete(Map.of("decision", "accept"));
        require(!result.isDone(), "an obsolete approval UI must never be able to approve");
        manager.stop(run);
        worker.completed();
        require(result.isDone() && run.state() == CodexTurnCoordinator.State.STOPPED,
                "stop must resolve abandoned approvals without granting permission");
        manager.close();
    }

    private static void failedCodexTurnIsReported() {
        FakeWorker worker = new FakeWorker("thread-failed");
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        CodexTurnCoordinator.Run run = manager.submit(input("report turn failure"), 3);
        manager.start(run);
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", Map.of("id", "turn-one", "status", "failed",
                        "error", Map.of("message", "sandbox permission denied"))));
        require(run.state() == CodexTurnCoordinator.State.FAILED && run.failure() != null
                && run.failure().getMessage().contains("sandbox permission denied"),
                "a failed Codex turn must never appear as an ordinary completion");
        require(manager.runningCount() == 0, "failed turn must release its slot");
        manager.close();
    }

    private static void compactionCapacityDoesNotCreateContinuationTurn() {
        FakeWorker worker = new FakeWorker("compact-capacity-thread");
        ArrayList<Runnable> retries = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (millis, task) -> retries.add(task));
        var run = manager.submit(new CodexTurnCoordinator.Submission(worker.id,
                "/compact", "/compact", "/compact", CWD, SCOPE,
                "gpt-test", "high", "compact", null, "test-config", List.of(), List.of()), 1);
        manager.start(run);
        worker.emit("turn/started", Map.of("threadId", worker.id,
                "turn", Map.of("id", "compact-turn")));
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("compact-turn")));
        require(run.state() == CodexTurnCoordinator.State.PAUSED && worker.closed
                        && worker.startTurnCalls == 0 && retries.isEmpty(),
                "Failed context compaction must not auto-start a normal continuation turn");
        manager.close();
    }

    private static void manualCompactionUsesThreadRpcAndPreservesOtherRuns() {
        FakeWorker compactWorker = new FakeWorker("existing-context-thread");
        FakeWorker otherWorker = new FakeWorker("parallel-normal-run");
        ArrayList<FakeWorker> workers = new ArrayList<>(List.of(compactWorker, otherWorker));
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> workers.removeFirst());
        var compact = manager.submit(new CodexTurnCoordinator.Submission(
                compactWorker.id, "/compact", "/compact", "/compact", CWD, SCOPE,
                "gpt-test", "high", "compact", null, "test-config", List.of(), List.of()), 2);
        var normal = manager.submit(input("parallel task"), 2);
        manager.start(compact);
        manager.start(normal);
        require(compactWorker.compactCalls == 1 && compactWorker.startTurnCalls == 0
                && normal.busy() && normal.state() == CodexTurnCoordinator.State.RUNNING,
                "Manual compact must issue thread/compact/start and never start a duplicate turn");
        compactWorker.emit("turn/started", Map.of("threadId", compactWorker.id,
                "turn", Map.of("id", "compaction-turn")));
        require(manager.steer(compact, "do something while compacting").isCompletedExceptionally()
                        && manager.updateRunningTurnSettings(compact,
                            "another-model", "high", "priority").isCompletedExceptionally()
                        && compactWorker.steerCalls == 0 && compactWorker.updateSettingsCalls == 0,
                "Compaction must not accept turn/steer or live settings mutation");
        compactWorker.emit("item/completed", Map.of("threadId", compactWorker.id,
                "turnId", "compaction-turn", "item", Map.of("id", "compact-item",
                        "type", "contextCompaction")));
        compactWorker.emit("turn/completed", Map.of("threadId", compactWorker.id,
                "turn", Map.of("id", "compaction-turn", "status", "completed")));
        require(compact.state() == CodexTurnCoordinator.State.COMPLETED && compactWorker.closed
                && normal.busy() && manager.runningCount() == 1,
                "Compaction completes asynchronously without interrupting parallel runs");
        otherWorker.completed();
        require(manager.runningCount() == 0 && normal.state() == CodexTurnCoordinator.State.COMPLETED,
                "Independent normal run must remain unaffected by compaction");
        manager.close();
    }

    private static void invalidTerminalStatusFailsClosed() {
        for (String status : List.of("inProgress", "unknown-status")) {
            FakeWorker worker = new FakeWorker("invalid-status-" + status);
            CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
            var run = manager.submit(input("Do not claim invalid statuses succeeded"), 1);
            manager.start(run);
            worker.emit("turn/completed", Map.of("threadId", worker.id,
                    "turn", Map.of("id", "turn-one", "status", status)));
            require(run.state() == CodexTurnCoordinator.State.FAILED && worker.closed,
                    "Unexpected terminal status MUST NOT be successful: " + status);
            manager.close();
        }
        FakeWorker missingStatus = new FakeWorker("missing-status");
        CodexTurnCoordinator missingManager = new CodexTurnCoordinator(scope -> missingStatus);
        var missingRun = missingManager.submit(input("Missing status"), 1);
        missingManager.start(missingRun);
        missingStatus.emit("turn/completed", Map.of("threadId", missingStatus.id,
                "turn", Map.of("id", "turn-one")));
        require(missingRun.state() == CodexTurnCoordinator.State.FAILED,
                "Missing status MUST NOT count as a success");
        missingManager.close();

        FakeWorker missingId = new FakeWorker("missing-id");
        CodexTurnCoordinator missingIdManager = new CodexTurnCoordinator(scope -> missingId);
        var missingIdRun = missingIdManager.submit(input("Missing turn ID"), 1);
        missingIdManager.start(missingIdRun);
        missingId.emit("turn/completed", Map.of("threadId", missingId.id,
                "turn", Map.of("status", "completed")));
        require(missingIdRun.state() == CodexTurnCoordinator.State.FAILED,
                "Missing terminal turn ID MUST NOT count as a success");
        missingIdManager.close();
    }

    private static void finalAnswerPreventsAutomaticCapacityReplay() {
        FakeWorker worker = new FakeWorker("partial-complete-then-failed");
        ArrayList<Runnable> retries = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (millis, task) -> retries.add(task));
        var run = manager.submit(input("Answer once only"), 1);
        manager.start(run);
        worker.emit("item/completed", Map.of("threadId", worker.id,
                "turnId", "turn-one", "item", Map.of("id", "a1",
                        "type", "agentMessage", "phase", "final_answer", "text", "Already answered")));
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("turn-one")));
        require(retries.isEmpty() && worker.startTurnCalls == 1 && worker.closed,
                "A finished answer followed by capacity failure MUST NOT start a duplicate turn");
        require(run.state() == CodexTurnCoordinator.State.PAUSED && run.failure() != null
                && run.failure().getMessage().contains("final answer"),
                "User must see why automatic continuation was suppressed");
        manager.close();

        FakeWorker terminalOnly = new FakeWorker("final-in-terminal-snapshot");
        ArrayList<Runnable> terminalRetries = new ArrayList<>();
        CodexTurnCoordinator terminalManager = new CodexTurnCoordinator(scope -> terminalOnly,
                (millis, task) -> terminalRetries.add(task));
        var terminalRun = terminalManager.submit(input("Do not duplicate snapshot"), 1);
        terminalManager.start(terminalRun);
        java.util.LinkedHashMap<String, Object> finalTurn = new java.util.LinkedHashMap<>(capacityTurn("turn-one"));
        finalTurn.put("items", List.of(Map.of("id", "a1", "type", "agentMessage",
                "phase", "final_answer", "text", "Already answered")));
        terminalOnly.emit("turn/completed", Map.of("threadId", terminalOnly.id, "turn", finalTurn));
        require(terminalRetries.isEmpty() && terminalRun.state() == CodexTurnCoordinator.State.PAUSED,
                "A terminal snapshot with final answer must also prevent automatic replay");
        terminalManager.close();
    }

    private static Map<String, Object> capacityTurn(String id) {
        return Map.of("id", id, "status", "failed", "error", Map.of(
                "message", "Selected model is at capacity. Please try a different model.",
                "codexErrorInfo", "serverOverloaded"));
    }

    private static void capacityFailureClassification() {
        require(CodexTurnCoordinator.isModelCapacityFailure(Map.of(
                "codexErrorInfo", "serverOverloaded")), "structured capacity error must match");
        require(CodexTurnCoordinator.isModelCapacityFailure(Map.of(
                "code", "server_overloaded")), "underscore variant must match");
        require(CodexTurnCoordinator.isModelCapacityFailure(Map.of(
                "message", "Selected model is at capacity. Please try a different model.")),
                "plain message must match");
        require(!CodexTurnCoordinator.isModelCapacityFailure(Map.of("code", 429,
                "message", "Rate limit exceeded")), "quota/rate limits must not trigger replay");
        require(!CodexTurnCoordinator.isModelCapacityFailure(Map.of(
                "message", "sandbox permission denied")), "auth/security errors must not trigger retry");
    }

    private static void capacityRetryContinuesSameThread() {
        FakeWorker worker = new FakeWorker("retry-thread");
        ArrayList<Runnable> timers = new ArrayList<>();
        ArrayList<Long> delays = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (delay, task) -> { timers.add(task); delays.add(delay); });
        var run = manager.submit(input("Retain my edits and continue"), 2);
        manager.start(run);
        require(worker.startTurnCalls == 1, "initial instruction must start exactly once");
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("turn-one")));
        require(run.state() == CodexTurnCoordinator.State.RETRYING && run.busy()
                && manager.runningCount() == 1 && timers.size() == 1 && !worker.closed,
                "model capacity must retain worker/slot and schedule a retry");
        require(delays.getFirst() >= 2_000 && delays.getFirst() < 2_300,
                "retry uses bounded backoff, not an immediate request storm");
        // A duplicate old terminal notification must not schedule a second retry.
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("turn-one")));
        require(timers.size() == 1, "duplicate completion must be ignored");
        timers.removeFirst().run();
        require(run.state() == CodexTurnCoordinator.State.RUNNING && worker.startTurnCalls == 2,
                "retry must start another turn in the SAME worker/thread");
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("turn-one")));
        require(run.state() == CodexTurnCoordinator.State.RUNNING && manager.runningCount() == 1,
                "an earlier retry's terminal event must not complete the active turn");
        int priorEvents = run.replay().events().size();
        worker.emit("item/completed", Map.of("threadId", worker.id, "turnId", "turn-one",
                "item", Map.of("id", "old-a1", "type", "agentMessage",
                        "phase", "final_answer", "text", "Stale output")));
        worker.emit("error", Map.of("threadId", worker.id, "turnId", "turn-one",
                "error", Map.of("message", "Stale failure")));
        require(run.replay().events().size() == priorEvents,
                "Late prior-turn output/errors must not pollute a later retry's UI history");
        require(worker.lastText.contains("Continue the most recent user task")
                && !worker.lastText.equals(run.submission().message())
                && "gpt-test".equals(worker.lastModel) && "high".equals(worker.lastEffort),
                "recovery must continue, not replay original prompt or silently change model/effort");
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", Map.of("id", "turn-two", "status", "completed")));
        require(run.state() == CodexTurnCoordinator.State.COMPLETED && manager.runningCount() == 0
                && worker.closed, "recovered worker must report success and release slot");
        manager.close();
    }

    private static void steeringUsesActiveTurnWithoutRestart() {
        FakeWorker worker = new FakeWorker("steer-thread");
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        var collection = new CompletableFuture<Void>();
        manager.addObserver(new CodexTurnCoordinator.Observer() {
            @Override public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) { }
            @Override public void onRunNotification(CodexTurnCoordinator.Run run,
                    String method, Map<String, Object> params) {
                if ("turn/completed".equals(method)) {
                    require(manager.steer(run, "During notification").isCompletedExceptionally(),
                            "a terminal notification closes steering before finish() starts");
                }
            }
            @Override public CompletableFuture<Void> prepareRunFinished(
                    CodexTurnCoordinator.Run run, Throwable failure) { return collection; }
            @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) { }
            @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
            @Override public CompletableFuture<Object> onRunServerRequest(
                    CodexTurnCoordinator.Run run, ServerRequest request) { return null; }
        });
        var run = manager.submit(input("Initial task"), 2);
        manager.start(run);
        require(run.state() == CodexTurnCoordinator.State.RUNNING, "turn must start running");
        run.recordLocalSteer("Please focus on tests");
        Map<String, Object> result = manager.steer(run, "Please focus on tests").join();
        require(run.replay().events().stream().anyMatch(e -> "item/localSteer".equals(e.method())
                        && "Please focus on tests".equals(e.params().get("text"))),
                "steering user text must survive background View navigation");
        require("turn-one".equals(result.get("turnId"))
                        && worker.steerCalls == 1 && worker.startTurnCalls == 1,
                "steering must be sent with current turn ID without creating a new turn");
        worker.completed();
        require(run.busy() && run.state() == CodexTurnCoordinator.State.COMPLETED
                        && manager.steer(run, "During collection").isCompletedExceptionally()
                        && worker.steerCalls == 1 && worker.startTurnCalls == 1,
                "final collection must not accept steering or schedule a second turn");
        collection.complete(null);
        require(!run.busy(), "final collection releases the run");
        require(manager.steer(run, "Too late").isCompletedExceptionally()
                        && worker.steerCalls == 1,
                "after completion, steering must fail without creating another turn");
        manager.close();
    }

    private static void liveSettingsApplyOnlyToActiveTurnAndRetry() {
        FakeWorker worker = new FakeWorker("settings-thread");
        ArrayList<Runnable> timers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (delay, task) -> timers.add(task));
        var run = manager.submit(input("Change model mid-turn"), 2);
        manager.start(run);
        Map<String, Object> updated = manager.updateRunningTurnSettings(
                run, "gpt-new", "medium", "priority").join();
        require("applied".equals(updated.get("status")) && worker.updateSettingsCalls == 1
                && "turn-one".equals(worker.lastUpdatedTurn),
                "Running settings must target only the active turn");
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("turn-one")));
        require(run.state() == CodexTurnCoordinator.State.RETRYING && timers.size() == 1,
                "Safe capacity failure should schedule a continuation");
        timers.remove(0).run();
        require("gpt-new".equals(worker.lastModel)
                && "medium".equals(worker.lastEffort)
                && "priority".equals(worker.lastTier),
                "Continuation MUST retain live settings confirmed by the App Server");
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", Map.of("id", "turn-two", "status", "completed")));
        require(manager.updateRunningTurnSettings(run, "gpt-new", "high", null)
                        .isCompletedExceptionally() && worker.updateSettingsCalls == 1,
                "Completed turns must not accept live settings changes");
        manager.close();
    }

    private static void capacityRetryExhaustionPauses() {
        FakeWorker worker = new FakeWorker("exhaust-thread");
        ArrayList<Runnable> timers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (delay, task) -> timers.add(task));
        var run = manager.submit(input("Never replay completed commands"), 1);
        manager.start(run);
        for (int attempt = 1; attempt <= 4; attempt++) {
            String turnId = attempt == 1 ? "turn-one" : "turn-" + (attempt == 2 ? "two" : attempt);
            worker.emit("turn/completed", Map.of("threadId", worker.id,
                    "turn", capacityTurn(turnId)));
            if (attempt <= 3) {
                require(run.state() == CodexTurnCoordinator.State.RETRYING
                        && run.capacityRetryCount() == attempt && timers.size() == 1,
                        "each transient failure schedules exactly one bounded retry");
                timers.removeFirst().run();
                worker.emit("turn/completed", Map.of("threadId", worker.id,
                        "turn", capacityTurn("turn-one")));
                if (attempt >= 2) {
                    worker.emit("turn/completed", Map.of("threadId", worker.id,
                            "turn", capacityTurn("turn-two")));
                }
                require(run.state() == CodexTurnCoordinator.State.RUNNING
                                && manager.runningCount() == 1 && timers.isEmpty(),
                        "delayed completion from any earlier retry must not terminate the active attempt");
            }
        }
        require(run.state() == CodexTurnCoordinator.State.PAUSED && run.failure() != null
                && manager.runningCount() == 0 && worker.startTurnCalls == 4
                && worker.closed, "retry exhaustion must pause with retained context");
        manager.close();
    }

    private static void capacityWithToolActivityPauses() {
        FakeWorker worker = new FakeWorker("side-effects-thread");
        ArrayList<Runnable> timers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (delay, task) -> timers.add(task));
        var run = manager.submit(input("Edit the project"), 1);
        manager.start(run);
        worker.emit("item/started", Map.of("threadId", worker.id,
                "item", Map.of("id", "command-1", "type", "commandExecution")));
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("turn-one")));
        require(run.state() == CodexTurnCoordinator.State.PAUSED && timers.isEmpty()
                && worker.startTurnCalls == 1 && manager.runningCount() == 0,
                "capacity following commands must NOT silently rerun edits");
        require(CodexTurnCoordinator.safeCapacityContinuation().contains("do not replay"),
                "manual recovery prompt must warn against duplicate side effects");
        manager.close();
    }

    private static void stopCapacityBackoffPreventsRetry() {
        FakeWorker worker = new FakeWorker("cancel-retry");
        ArrayList<Runnable> timers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker,
                (delay, task) -> timers.add(task));
        var run = manager.submit(input("Stop while waiting"), 1);
        manager.start(run);
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", capacityTurn("turn-one")));
        manager.stop(run);
        timers.removeFirst().run();
        require(run.state() == CodexTurnCoordinator.State.STOPPED && worker.startTurnCalls == 1
                && manager.runningCount() == 0 && worker.closed,
                "stop during backoff must cancel retry without touching other workers");
        manager.close();
    }

    private static void capacityFailureDoesNotHaltOtherWorkers() {
        ArrayList<FakeWorker> workers = new ArrayList<>();
        ArrayList<Runnable> timers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> {
            FakeWorker worker = new FakeWorker("parallel-capacity-" + workers.size());
            workers.add(worker);
            return worker;
        }, (delay, task) -> timers.add(task));
        var a = manager.submit(input("A"), 3);
        var b = manager.submit(input("B"), 3);
        var c = manager.submit(input("C"), 3);
        manager.start(a); manager.start(b); manager.start(c);
        workers.getFirst().emit("turn/completed", Map.of("threadId", workers.getFirst().id,
                "turn", capacityTurn("turn-one")));
        require(a.state() == CodexTurnCoordinator.State.RETRYING
                && b.state() == CodexTurnCoordinator.State.RUNNING
                && c.state() == CodexTurnCoordinator.State.RUNNING
                && manager.runningCount() == 3, "retrying A must not affect B/C");
        workers.get(1).completed();
        workers.get(2).completed();
        timers.getFirst().run();
        workers.getFirst().emit("turn/completed", Map.of("threadId", workers.getFirst().id,
                "turn", Map.of("id", "turn-two", "status", "completed")));
        require(manager.runningCount() == 0 && a.state() == CodexTurnCoordinator.State.COMPLETED
                && b.state() == CodexTurnCoordinator.State.COMPLETED
                && c.state() == CodexTurnCoordinator.State.COMPLETED,
                "three parallel tasks must complete regardless of capacity on one worker");
        manager.close();
    }

    private static void backgroundReplaySurvivesCompletion() {
        ArrayList<FakeWorker> workers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> {
            FakeWorker worker = new FakeWorker("background-" + workers.size());
            workers.add(worker);
            return worker;
        });
        ArrayList<CodexTurnCoordinator.Run> runs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CodexTurnCoordinator.Run run = manager.submit(input("Task " + i), 3);
            runs.add(run);
            manager.start(run);
        }
        // No View is attached. Notifications still form each thread's transcript.
        for (int cycle = 0; cycle < 10; cycle++) {
            for (int i = 0; i < 3; i++) {
                FakeWorker worker = workers.get(i);
                worker.emit("item/agentMessage/delta", Map.of("threadId", worker.id,
                        "itemId", "answer", "delta", "task-" + i + "/" + cycle + " "));
                require(runs.get(i).replay().sequence() == cycle + 1,
                        "switching/readback must not discard another thread's events");
            }
        }
        for (int i = 0; i < 3; i++) {
            FakeWorker worker = workers.get(i);
            worker.emit("item/completed", Map.of("threadId", worker.id, "item",
                    Map.of("id", "answer", "type", "agentMessage", "text", "result-" + i)));
            worker.completed();
            require(!runs.get(i).busy() && worker.closed, "background task must complete without a View");
            String expected = "result-" + i;
            require(runs.get(i).replay().events().stream().anyMatch(event -> expected.equals(
                    jp.updateit.editroom.mcchappy.core.JsonValues.nestedString(event.params(), "item", "text"))),
                    "closed worker must retain the correct final response, without RPC readback");
        }
        require(manager.runningCount() == 0, "all three independent tasks must release their slots");
        manager.close();
    }

    private static void observerFailureCannotStopWork() {
        FakeWorker worker = new FakeWorker("broken-view");
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        manager.addObserver(new CodexTurnCoordinator.Observer() {
            @Override public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) {
                throw new IllegalStateException("disposed view");
            }
            @Override public void onRunNotification(CodexTurnCoordinator.Run run,
                    String method, Map<String, Object> params) { throw new IllegalStateException("render error"); }
            @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) {
                throw new IllegalStateException("disposed view");
            }
            @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) {
                throw new IllegalStateException("disposed view");
            }
            @Override public CompletableFuture<Object> onRunServerRequest(CodexTurnCoordinator.Run run,
                    ServerRequest request) { return null; }
        });
        var run = manager.submit(input("continue despite broken observer"), 3);
        manager.start(run);
        require(worker.startTurnCalls == 1 && run.busy(), "onRunReady failure must not abort launching Codex");
        worker.completed();
        require(run.state() == CodexTurnCoordinator.State.COMPLETED && worker.closed,
                "notification/completion observer failure must not kill or leak a worker");
        manager.close();
    }

    private static void sessionHistoryIsCreationBasedAndSurvivesTrimming() {
        ArrayList<FakeWorker> workers = new ArrayList<>();
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> {
            FakeWorker worker = new FakeWorker("session-" + workers.size());
            workers.add(worker);
            return worker;
        });
        var old = input("resume yesterday");
        var resumed = manager.submit(new CodexTurnCoordinator.Submission("session-0", old.displayText(),
                old.rawInstruction(), old.message(), old.cwd(), old.scope(), old.model(), old.effort(),
                old.mode(), old.serviceTier(), old.configurationSignature(), old.dynamicTools(), old.attachments()), 3);
        manager.start(resumed);
        workers.getFirst().completed();
        require(!manager.isSessionThread("session-0") && manager.sessionHistory().isEmpty(),
                "resuming an old thread must not turn it into a newly-created session thread");
        for (int i = 1; i <= 140; i++) {
            var run = manager.submit(input("new " + i), 3);
            manager.start(run);
            workers.getLast().completed();
        }
        require(manager.recentRuns().size() < 140 && manager.sessionHistory().size() == 140
                        && manager.isSessionThread("session-1"),
                "session membership/history must survive trimming the heavier live-run cache");
        require(!manager.isSessionThread("other-project-old-thread"), "a project change cannot admit old threads");
        manager.close();
        CodexTurnCoordinator fresh = new CodexTurnCoordinator(scope -> new FakeWorker("fresh"));
        require(fresh.sessionHistory().isEmpty(), "Eclipse restart resets session history");
        fresh.close();
    }

    private static void closeResolvesPendingRequests() {
        FakeWorker worker = new FakeWorker("shutdown");
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        var run = manager.submit(input("pending during shutdown"), 3);
        manager.start(run);
        var response = worker.request(new ServerRequest(17, "item/commandExecution/requestApproval", Map.of()));
        require(!response.isDone(), "request must really be awaiting a user");
        manager.close();
        require(response.isDone() && !run.busy() && worker.closed && manager.runningCount() == 0,
                "plugin shutdown must settle pending requests and close workers exactly once");
    }

    private static void serverResolvedRequestDoesNotStayWaiting() {
        FakeWorker worker = new FakeWorker("resolved");
        CodexTurnCoordinator manager = new CodexTurnCoordinator(scope -> worker);
        var run = manager.submit(input("question resolved elsewhere"), 3);
        manager.start(run);
        var response = worker.request(new ServerRequest(9, "item/tool/requestUserInput", Map.of()));
        require(run.needsUserInput(), "question must set attention state");
        worker.emit("serverRequest/resolved", Map.of("threadId", worker.id, "requestId", 9));
        require(response.isDone() && !run.needsUserInput() && run.busy(),
                "resolved request must clear the waiting badge without stopping work");
        manager.close();
    }

    private static void require(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeWorker implements CodexTurnCoordinator.Worker {
        private final String id;
        private CodexUiService.Listener listener;
        private CompletableFuture<ThreadSession> threadHandshake;
        private CompletableFuture<Map<String, Object>> turnHandshake;
        private int startTurnCalls;
        private String lastText;
        private String lastModel;
        private String lastEffort;
        private int interruptCalls;
        private int compactCalls;
        private CompletableFuture<Map<String, Object>> interruptResponse;
        private int steerCalls;
        private int updateSettingsCalls;
        private String lastUpdatedTurn;
        private String lastTier;
        private boolean closed;

        FakeWorker(String id) { this.id = id; }
        ThreadSession session() {
            ThreadSnapshot snapshot = ThreadSnapshot.fromMap(Map.of("id", id, "turns", List.of()));
            return new ThreadSession(snapshot, "gpt-test", "openai", "high");
        }
        @Override public void addListener(CodexUiService.Listener listener) { this.listener = listener; }
        @Override public CompletableFuture<Void> connect() { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
                List<Map<String, Object>> tools, ProjectScope scope, String tier) {
            return threadHandshake == null ? CompletableFuture.completedFuture(session()) : threadHandshake;
        }
        @Override public CompletableFuture<ThreadSession> resumeThreadSession(
                String threadId, String model, ProjectScope scope) {
            return CompletableFuture.completedFuture(session());
        }
        @Override public CompletableFuture<Map<String, Object>> startTurn(String threadId, String text,
                Path cwd, String model, String effort, String mode, ProjectScope scope, String tier) {
            startTurnCalls++;
            lastText = text;
            lastModel = model;
            lastEffort = effort;
            lastTier = tier;
            String currentTurn = startTurnCalls == 1 ? "turn-one"
                    : startTurnCalls == 2 ? "turn-two" : "turn-" + startTurnCalls;
            return turnHandshake == null
                    ? CompletableFuture.completedFuture(Map.of("turn", Map.of("id", currentTurn)))
                    : turnHandshake;
        }
        @Override public CompletableFuture<Map<String, Object>> compactThread(String threadId) {
            compactCalls++;
            return CompletableFuture.completedFuture(Map.of());
        }
        @Override public CompletableFuture<Map<String, Object>> steerTurn(String threadId,
                String expectedTurnId, String text) {
            steerCalls++;
            return CompletableFuture.completedFuture(Map.of("turnId", expectedTurnId));
        }
        @Override public CompletableFuture<Map<String, Object>> updateRunningTurnSettings(
                String threadId, String turnId, String model, String effort, String serviceTier) {
            updateSettingsCalls++;
            lastUpdatedTurn = turnId;
            return CompletableFuture.completedFuture(Map.of("status", "applied"));
        }
        @Override public CompletableFuture<Map<String, Object>> interrupt(String threadId, String turnId) {
            interruptCalls++;
            return interruptResponse == null
                    ? CompletableFuture.completedFuture(Map.of()) : interruptResponse;
        }
        @Override public CompletableFuture<ThreadSnapshot> readThread(String threadId) {
            return CompletableFuture.completedFuture(session().thread());
        }
        void emit(String method, Map<String, Object> params) { listener.onNotification(method, params); }
        CompletableFuture<Object> request(ServerRequest request) { return listener.onServerRequest(request); }
        void completed() { emit("turn/completed", Map.of("threadId", id,
                "turn", Map.of("id", "turn-one", "status", "completed"))); }
        @Override public void close() { closed = true; }
    }
}
