package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.TrustedToolApprovals;
import jp.updateit.editroom.mcchappy.core.WorkspaceEditTools;
import jp.updateit.editroom.mcchappy.core.WorkspaceReadTools;
import jp.updateit.editroom.mcchappy.core.WorkspaceReadCommandApprovals;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/**
 * Plugin-lifetime turn owner. Every accepted turn has a dedicated App Server process.
 * A View may be replaced/closed without cancelling outstanding Codex work.
 * No SWT objects are retained by a Run; observers are explicitly detachable.
 */
final class CodexTurnCoordinator implements AutoCloseable {
    interface Observer {
        void onRunReady(Run run, ThreadSession session);
        /**
         * Preparation must finish before the server can execute this request.
         * Register work synchronously and return its future; do not block here.
         */
        default CompletableFuture<Void> prepareTurn(Run run) {
            return CompletableFuture.completedFuture(null);
        }
        /** Finish local evidence collection off SWT before publishing completion. */
        default CompletableFuture<Void> prepareRunFinished(Run run, Throwable failure) {
            return CompletableFuture.completedFuture(null);
        }
        void onRunNotification(Run run, String method, Map<String, Object> params);
        default void onRunEvent(Run run, RunEventJournal.Event event) {
            onRunNotification(run, event.method(), event.params());
        }
        void onRunFinished(Run run, Throwable failure);
        void onRunStatus(Run run, String status);
        CompletableFuture<Object> onRunServerRequest(Run run, ServerRequest request);
    }

    record DraftAttachment(String label, String content, Path sourcePath) { }

    record Submission(String previousThreadId, String displayText, String rawInstruction,
            String message, Path cwd, ProjectScope scope, String model, String effort,
            String mode, String serviceTier, String configurationSignature,
            List<Map<String, Object>> dynamicTools, List<DraftAttachment> attachments, boolean svnCommitAllowed) {
        Submission(String previousThreadId, String displayText, String rawInstruction,
                String message, Path cwd, ProjectScope scope, String model, String effort,
                String mode, String serviceTier, String configurationSignature,
                List<Map<String,Object>> dynamicTools, List<DraftAttachment> attachments) {
            this(previousThreadId, displayText, rawInstruction, message, cwd, scope, model, effort,
                    mode, serviceTier, configurationSignature, dynamicTools, attachments, false);
        }
        Submission {
            if (message == null || message.isBlank() || cwd == null || scope == null) {
                throw new IllegalArgumentException("Turn requires a message, CWD and immutable scope");
            }
            dynamicTools = dynamicTools == null ? List.of() : List.copyOf(dynamicTools);
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }
    }

    /** Isolates each OS process and permits deterministic no-network concurrency tests. */
    interface Worker extends AutoCloseable {
        void addListener(CodexUiService.Listener listener);
        CompletableFuture<Void> connect();
        CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
                List<Map<String, Object>> tools, ProjectScope scope, String tier);
        CompletableFuture<ThreadSession> resumeThreadSession(String id, String model, ProjectScope scope);
        CompletableFuture<Map<String, Object>> startTurn(String threadId, String text, Path cwd,
                String model, String effort, String mode, ProjectScope scope, String tier);
        default CompletableFuture<Map<String, Object>> steerTurn(
                String threadId, String expectedTurnId, String text) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException("turn/steer is unavailable"));
        }
        default CompletableFuture<Map<String, Object>> updateRunningTurnSettings(
                String threadId, String turnId, String model, String effort, String serviceTier) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException(
                    "turn/settings/update is unavailable"));
        }
        default CompletableFuture<Map<String, Object>> compactThread(String threadId) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException(
                    "thread/compact/start is unavailable"));
        }
        CompletableFuture<Map<String, Object>> interrupt(String threadId, String turnId);
        CompletableFuture<ThreadSnapshot> readThread(String threadId);
        @Override void close();
    }

    private static final class ProcessWorker implements Worker {
        private final CodexUiService service;
        ProcessWorker(ProjectScope scope) { service = new CodexUiService(() -> scope); }
        ProcessWorker(ProjectScope scope, List<String> extraConfigOverrides) {
            service = new CodexUiService(() -> scope, extraConfigOverrides);
        }
        @Override public void addListener(CodexUiService.Listener listener) { service.addListener(listener); }
        @Override public CompletableFuture<Void> connect() { return service.connect(); }
        @Override public CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
                List<Map<String, Object>> tools, ProjectScope scope, String tier) {
            return service.startThreadSession(cwd, model, tools, scope, tier);
        }
        @Override public CompletableFuture<ThreadSession> resumeThreadSession(
                String id, String model, ProjectScope scope) {
            return service.resumeThreadSession(id, model, scope);
        }
        @Override public CompletableFuture<Map<String, Object>> startTurn(String threadId, String text,
                Path cwd, String model, String effort, String mode, ProjectScope scope, String tier) {
            return service.startTurn(threadId, text, cwd, model, effort, mode, scope, tier);
        }
        @Override public CompletableFuture<Map<String, Object>> steerTurn(
                String threadId, String expectedTurnId, String text) {
            return service.steerTurn(threadId, expectedTurnId, text);
        }
        @Override public CompletableFuture<Map<String, Object>> updateRunningTurnSettings(
                String threadId, String turnId, String model, String effort, String serviceTier) {
            return service.updateRunningTurnSettings(threadId, turnId, model, effort, serviceTier);
        }
        @Override public CompletableFuture<Map<String, Object>> compactThread(String threadId) {
            return service.compactThread(threadId);
        }
        @Override public CompletableFuture<Map<String, Object>> interrupt(String threadId, String turnId) {
            return service.interrupt(threadId, turnId);
        }
        @Override public CompletableFuture<ThreadSnapshot> readThread(String threadId) {
            return service.readThreadWindow(threadId);
        }
        @Override public void close() { service.close(); }
    }

    enum State { STARTING, RUNNING, RETRYING, STOPPING, COMPLETED, STOPPED, PAUSED, FAILED }

    /**
     * PRIMARY: ordinary Agent/Plan turn. LEAD: MULTIPLE-mode lead agent (counts
     * toward the ordinary parallel limit). WORKER/ADVISOR: team members admitted by
     * {@link MultipleAgentCoordinator} through its own worker pool.
     */
    enum Role { PRIMARY, LEAD, WORKER, ADVISOR }

    /**
     * Codex's own sub-agent delegation is disabled in every MULTIPLE process so
     * the plug-in alone enforces the worker limit and the no-re-delegation rule.
     */
    static final List<String> TEAM_PROCESS_CONFIG_OVERRIDES = List.of(
            "features.multi_agent=false", "features.multi_agent_v2=false");

    static final class Run {
        final SvnCallRegistry svnCalls = new SvnCallRegistry();
        private final String localId = "local:" + UUID.randomUUID();
        private final Submission submission;
        private final Worker worker;
        private final long createdAt = Instant.now().getEpochSecond();
        private final AtomicBoolean stopRequested = new AtomicBoolean();
        private final AtomicBoolean interruptSent = new AtomicBoolean();
        private final AtomicBoolean finished = new AtomicBoolean();
        // Admission of preparation/turn-start and terminal state changes share
        // one lock. A cancelled run must not acquire an orphaned capture after
        // its final collector has already run. Never wait for futures here.
        private final Object lifecycleLock = new Object();
        private final CompletableFuture<Void> completion = new CompletableFuture<>();
        private volatile boolean completionReady;
        private final AtomicBoolean launched = new AtomicBoolean();
        private final RunEventJournal journal = new RunEventJournal();
        // Approval decisions must never use a truncated display/replay payload.
        private final LinkedHashMap<String, Map<String, Object>> approvalFileItems = new LinkedHashMap<>();
        private volatile ThreadSnapshot initialThread;
        private final long startedNanos = System.nanoTime();
        private volatile long elapsedMillis = -1L;
        private volatile String threadId;
        private volatile String turnId;
        // Explicit in-flight setting changes are scoped to THIS run/turn. If a
        // capacity failure starts a continuation, do not restore stale settings.
        private volatile String currentModel;
        private volatile String currentEffort;
        private volatile String currentServiceTier;
        private volatile State state = State.STARTING;
        private volatile String diagnostic = "Starting Codex";
        private volatile Throwable failure;
        private volatile boolean hasStartedTurn;
        // Fail closed: once this submission may have touched external state, never
        // replay it automatically after a transient model-capacity failure.
        private volatile boolean mayHaveSideEffects;
        // Codex can emit a complete final_answer and subsequently fail because
        // of a transport error. Automatically continuing would duplicate output.
        private volatile boolean finalAnswerEmitted;
        private volatile Map<String, Object> lastServerError = Map.of();
        private volatile int capacityRetryCount;
        private volatile String lastCompletedTurnId;
        // A delayed terminal event for ANY earlier retry must never finish a
        // later attempt. A single lastCompletedTurnId is insufficient.
        private final LinkedHashSet<String> completedTurnIds = new LinkedHashSet<>();
        private final Object pendingRequestsLock = new Object();
        private final ArrayList<PendingRequest> pendingRequests = new ArrayList<>();
        private final Role role;
        private final Run parent;
        private volatile MultipleAgentCoordinator.Team team;
        private volatile String lastAgentMessage;

        private Run(Submission submission, Worker worker) {
            this(submission, worker, Role.PRIMARY, null);
        }

        private Run(Submission submission, Worker worker, Role role, Run parent) {
            this.submission = submission;
            this.worker = worker;
            this.role = role == null ? Role.PRIMARY : role;
            this.parent = parent;
            this.threadId = submission.previousThreadId();
            this.currentModel = submission.model();
            this.currentEffort = submission.effort();
            this.currentServiceTier = submission.serviceTier();
        }

        String localId() { return localId; }
        Role role() { return role; }
        /** The MULTIPLE lead that owns this worker/advisor run, otherwise null. */
        Run parentRun() { return parent; }
        /** Team owned by a LEAD run, otherwise null. */
        MultipleAgentCoordinator.Team team() { return team; }
        /** Text of the most recent completed agentMessage item (the final answer once finished). */
        String lastAgentMessage() { return lastAgentMessage; }
        /** Completes after finish() and all completion observers ran. */
        CompletableFuture<Void> completionFuture() { return completion; }
        String threadId() { return threadId; }
        String turnId() { return turnId; }
        String title() {
            String text = submission.displayText() == null ? "" : submission.displayText().strip()
                    .replaceAll("\\s+", " ");
            return text.codePointCount(0, text.length()) > 110
                    ? text.substring(0, text.offsetByCodePoints(0, 109)) + "…" : text;
        }
        long createdAt() { return createdAt; }
        State state() { return state; }
        boolean busy() { return !finished.get() || !completionReady; }
        // turn/completed reaches observers before finish() closes the worker.
        // A capacity retry clears turnId and must not close the next attempt.
        boolean finishing() {
            String active = turnId;
            return !completionReady && (finished.get()
                    || (active != null && active.equals(lastCompletedTurnId)));
        }
        boolean stopped() { return stopRequested.get(); }
        int pendingRequestCount() {
            synchronized (pendingRequestsLock) {
                return pendingRequests.size();
            }
        }
        boolean needsUserInput() { return pendingRequestCount() > 0; }
        Throwable failure() { return failure; }
        boolean hasStartedTurn() { return hasStartedTurn; }
        int capacityRetryCount() { return capacityRetryCount; }
        String diagnostic() { return diagnostic; }
        Submission submission() { return submission; }
        ThreadSnapshot initialThread() { return initialThread; }
        RunEventJournal.Snapshot replay() { return journal.snapshot(); }
        List<RunEventJournal.Event> teamEvents(long after, long through) {
            return journal.teamEvents(after, through);
        }
        void recordLocalSteer(String text) {
            // Preserve supplemental user messages when the View is switched or
            // closed. These belong to this run, never the currently selected UI.
            journal.record("item/localSteer", Map.of("text", text, "threadId", threadId));
        }
        void recordLocalUserInput(String text) {
            journal.record("item/localUserInput", Map.of("text", text,
                    "threadId", threadId == null ? "" : threadId));
        }
        void recordLocalSteerRejection(String message) {
            journal.record("item/localSteerRejected", Map.of("message", message,
                    "threadId", threadId == null ? "" : threadId));
        }
        void recordLocalSettingsUpdate(String description) {
            journal.record("item/localSettingsUpdate", Map.of(
                    "message", description, "threadId", threadId == null ? "" : threadId));
        }
        void recordLocalSettingsRejection(String description) {
            journal.record("item/localSettingsRejected", Map.of(
                    "message", description, "threadId", threadId == null ? "" : threadId));
        }
        synchronized Map<String, Object> approvalFileItem(String itemId) {
            return approvalFileItems.get(itemId);
        }
        private synchronized void retainApprovalFileItem(Map<String, Object> params) {
            Map<String, Object> item = JsonValues.object(params.get("item"));
            String id = JsonValues.string(item.get("id"));
            if (id != null && "fileChange".equals(JsonValues.string(item.get("type")))) {
                approvalFileItems.put(id, params);
                while (approvalFileItems.size() > 64) {
                    approvalFileItems.remove(approvalFileItems.keySet().iterator().next());
                }
            }
        }
        long elapsedMillis() {
            return elapsedMillis >= 0L ? elapsedMillis
                    : java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        }

        CompletableFuture<ThreadSnapshot> readThread() {
            if (threadId == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("Thread is not created yet"));
            }
            return worker.readThread(threadId);
        }
    }

    /** One response future lives until an actual user decision or turn termination. */
    private static final class PendingRequest {
        private final ServerRequest request;
        private final CompletableFuture<Object> response = new CompletableFuture<>();
        private boolean dispatched;
        private boolean committed;
        private long generation;

        private PendingRequest(ServerRequest request) { this.request = request; }
    }

    private static final int MAX_PENDING_APPROVALS = 8;
    private static final int CAPACITY_MAX_RETRIES = 3;
    // turn/interrupt acknowledgement does not guarantee a completion event.
    // A separate process per Run makes it safe to force-close only this worker.
    private static final long STOP_ESCALATION_MILLIS = 10_000L;
    private static final long[] CAPACITY_BACKOFF_MILLIS = { 2_000L, 5_000L, 12_000L };

    @FunctionalInterface
    interface RetryScheduler {
        void schedule(long millis, Runnable task);
    }

    /** Not a replay of completed tools: the new turn continues from the existing thread. */
    private static final String CAPACITY_CONTINUATION =
            "The preceding turn was interrupted by a temporary model-capacity failure. "
            + "Continue the most recent user task using this thread's existing history and the "
            + "current workspace state. Check which steps already completed; do not replay "
            + "completed commands, edits, or other external side effects. "
            + "Finish the remaining work and report the result.";

    static String safeCapacityContinuation() { return CAPACITY_CONTINUATION; }

    private static void delayedRetry(long millis, Runnable task) {
        CompletableFuture.delayedExecutor(millis, TimeUnit.MILLISECONDS).execute(task);
    }

    /** Only identify model *capacity*, not quota exhaustion, permissions or 429 rate limits. */
    static boolean isModelCapacityFailure(Map<String, Object> error) {
        if (error == null || error.isEmpty()) return false;
        for (String key : List.of("codexErrorInfo", "codex_error_info", "code", "type")) {
            String code = JsonValues.string(error.get(key));
            if (code != null) {
                String canonical = code.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
                if ("serveroverloaded".equals(canonical) || "modelatcapacity".equals(canonical)) {
                    return true;
                }
            }
        }
        String message = JsonValues.string(error.get("message"));
        if (message != null) {
            String value = message.toLowerCase(Locale.ROOT);
            if (value.contains("selected model is at capacity")
                    || value.contains("model is at capacity")) return true;
        }
        return false;
    }

    private static boolean isFinalAnswerItem(Map<String, Object> item) {
        return "agentMessage".equals(JsonValues.string(item.get("type")))
                && "final_answer".equals(JsonValues.string(item.get("phase")));
    }

    private static boolean isSideEffectCandidate(String type) {
        // An unknown item type is potentially effectful. Pure textual events are not.
        return type == null || !("reasoning".equals(type) || "agentMessage".equals(type)
                || "userMessage".equals(type) || "plan".equals(type));
    }


    private final Function<ProjectScope, Worker> workerFactory;
    private final Function<ProjectScope, Worker> teamWorkerFactory;
    private final MultipleAgentCoordinator teams;
    private final RetryScheduler retryScheduler;
    private final RetryScheduler stopScheduler;
    private final CopyOnWriteArrayList<Observer> observers = new CopyOnWriteArrayList<>();
    private final java.util.Set<CompletableFuture<Void>> pendingCompletions =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    CodexTurnCoordinator() {
        this(ProcessWorker::new, scope -> new ProcessWorker(scope, TEAM_PROCESS_CONFIG_OVERRIDES),
                CodexTurnCoordinator::delayedRetry, CodexTurnCoordinator::delayedRetry);
    }

    CodexTurnCoordinator(Function<ProjectScope, Worker> workerFactory) {
        this(workerFactory, CodexTurnCoordinator::delayedRetry);
    }

    CodexTurnCoordinator(Function<ProjectScope, Worker> workerFactory, RetryScheduler retryScheduler) {
        this(workerFactory, retryScheduler, CodexTurnCoordinator::delayedRetry);
    }

    CodexTurnCoordinator(Function<ProjectScope, Worker> workerFactory,
            RetryScheduler retryScheduler, RetryScheduler stopScheduler) {
        this(workerFactory, workerFactory, retryScheduler, stopScheduler);
    }

    CodexTurnCoordinator(Function<ProjectScope, Worker> workerFactory,
            Function<ProjectScope, Worker> teamWorkerFactory,
            RetryScheduler retryScheduler, RetryScheduler stopScheduler) {
        this.workerFactory = java.util.Objects.requireNonNull(workerFactory, "workerFactory");
        this.teamWorkerFactory = java.util.Objects.requireNonNull(teamWorkerFactory, "teamWorkerFactory");
        this.retryScheduler = java.util.Objects.requireNonNull(retryScheduler, "retryScheduler");
        this.stopScheduler = java.util.Objects.requireNonNull(stopScheduler, "stopScheduler");
        this.teams = new MultipleAgentCoordinator(this, retryScheduler);
        addObserver(teams);
    }

    MultipleAgentCoordinator teams() { return teams; }
    private final LinkedHashMap<String, Run> runs = new LinkedHashMap<>();
    // Exact membership, not updatedAt or a project path. Kept independently of
    // the bounded live-run cache for the lifetime of this Eclipse process.
    private final LinkedHashMap<String, jp.updateit.editroom.mcchappy.core.ThreadHistoryPage.Entry> sessionThreads = new LinkedHashMap<>();
    private int runningCount;
    private boolean closed;

    void addObserver(Observer observer) {
        if (observer != null) {
            observers.addIfAbsent(observer);
        }
    }

    void removeObserver(Observer observer) {
        observers.remove(observer);
    }

    synchronized int runningCount() { return runningCount; }

    /** Retry requests after the user selects a background run in the history pane. */
    void deliverPendingRequests(Run run) {
        if (run == null || !run.busy()) {
            return;
        }
        List<PendingRequest> snapshot;
        synchronized (run.pendingRequestsLock) {
            snapshot = List.copyOf(run.pendingRequests);
        }
        for (PendingRequest pending : snapshot) {
            dispatchPendingRequest(run, pending);
        }
    }

    /** An SWT navigation/disposal invalidated an unanswered UI callback. Keep the RPC open. */
    void deferPendingRequest(Run run, ServerRequest request) {
        if (run == null || request == null || !run.busy()) {
            return;
        }
        synchronized (run.pendingRequestsLock) {
            for (PendingRequest pending : run.pendingRequests) {
                if (pending.request == request && !pending.response.isDone() && !pending.committed) {
                    pending.dispatched = false;
                    pending.generation++; // Invalidate any stale UI response.
                    break;
                }
            }
        }
    }

    private CompletableFuture<Object> awaitUserDecision(Run run, ServerRequest request) {
        PendingRequest pending = new PendingRequest(request);
        synchronized (run.pendingRequestsLock) {
            if (run.finished.get() || run.pendingRequests.size() >= MAX_PENDING_APPROVALS) {
                return CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }
            run.pendingRequests.add(pending);
        }
        pending.response.whenComplete((result, error) -> {
            synchronized (run.pendingRequestsLock) {
                run.pendingRequests.remove(pending);
            }
            if (run.busy()) {
                run.diagnostic = run.needsUserInput() ? "Waiting for user input" : "Codex is working";
                notifyRunStatus(run, run.diagnostic);
                deliverPendingRequests(run); // Next queued question or approval.
            }
        });
        run.diagnostic = "Waiting for user input";
        notifyRunStatus(run, run.diagnostic);
        dispatchPendingRequest(run, pending);
        return pending.response;
    }

    private void dispatchPendingRequest(Run run, PendingRequest pending) {
        long generation;
        synchronized (run.pendingRequestsLock) {
            if (run.finished.get() || pending.response.isDone() || pending.dispatched || pending.committed) {
                return;
            }
            // Dialogs are exclusive. Never auto-answer a previous prompt just
            // because another server request arrived for the same run.
            for (PendingRequest earlier : run.pendingRequests) {
                if (earlier == pending) {
                    break;
                }
                if (!earlier.response.isDone()) {
                    return;
                }
            }
            pending.dispatched = true;
            generation = ++pending.generation;
        }
        for (Observer observer : observers) {
            CompletableFuture<Object> decision;
            try {
                decision = observer.onRunServerRequest(run, pending.request);
            } catch (RuntimeException error) {
                CodexPlugin.logError("Unable to display Codex request", error);
                continue;
            }
            if (decision != null) {
                decision.whenComplete((value, error) -> {
                    synchronized (run.pendingRequestsLock) {
                        if (run.finished.get() || !pending.dispatched
                                || pending.generation != generation || pending.committed) {
                            return; // Detached View or an earlier approval dialog.
                        }
                        // Commit ownership atomically with the generation check.
                        // Complete OUTSIDE this lock: observers may navigate and
                        // must never deadlock with runDisplayLock on the UI thread.
                        if (error == null) pending.committed = true;
                    }
                    if (error == null) {
                        pending.response.complete(value);
                    } else {
                        CodexPlugin.logError("Codex request UI failed", unwrap(error));
                        deferPendingRequest(run, pending.request);
                        notifyRunStatus(run, "Waiting for user input");
                    }
                });
                return;
            }
        }
        // No selected View. The CLI is still alive: do NOT silently answer 'decline'.
        deferPendingRequest(run, pending.request);
    }

    private void resolvePendingRequest(Run run, Object requestId) {
        if (requestId == null) return;
        List<PendingRequest> resolved;
        synchronized (run.pendingRequestsLock) {
            resolved = run.pendingRequests.stream().filter(pending ->
                    String.valueOf(requestId).equals(String.valueOf(pending.request.id()))).toList();
            for (PendingRequest pending : resolved) {
                pending.dispatched = false;
                pending.committed = true;
                pending.generation++;
            }
        }
        // Release the local response/slot; the server has already resolved this request.
        for (PendingRequest pending : resolved) pending.response.complete(Map.of());
    }

    private void notifyRunStatus(Run run, String message) {
        for (Observer observer : observers) {
            try {
                observer.onRunStatus(run, message);
            } catch (RuntimeException error) {
                CodexPlugin.logError("Codex status observer failed", error);
            }
        }
    }

    synchronized List<Run> recentRuns() {
        // Keep history bounded even when an Eclipse session remains open for days.
        return List.copyOf(runs.values());
    }

    synchronized boolean isSessionThread(String threadId) {
        return threadId != null && sessionThreads.containsKey(threadId);
    }

    synchronized List<jp.updateit.editroom.mcchappy.core.ThreadHistoryPage.Entry> sessionHistory() {
        ArrayList<jp.updateit.editroom.mcchappy.core.ThreadHistoryPage.Entry> result = new ArrayList<>(sessionThreads.values());
        result.sort(java.util.Comparator.comparingLong(jp.updateit.editroom.mcchappy.core.ThreadHistoryPage.Entry::timestamp).reversed());
        return List.copyOf(result);
    }

    synchronized Run latestForThread(String threadId) {
        Run latest = null;
        for (Run run : runs.values()) {
            if (threadId != null && threadId.equals(run.threadId)) latest = run;
        }
        return latest;
    }

    synchronized Run runningForThread(String threadId) {
        if (threadId == null) {
            return null;
        }
        Run latest = null;
        for (Run run : runs.values()) {
            if (threadId.equals(run.threadId) && run.busy()) {
                latest = run;
            }
        }
        return latest;
    }

    synchronized Run submit(Submission submission, int limit) {
        return submit(submission, limit, null);
    }

    /**
     * @param teamSettings non-null admits a MULTIPLE lead: it uses one ordinary
     *        parallel slot, a process with Codex's own delegation disabled, and
     *        owns a team whose workers use the separate MULTIPLE pool.
     */
    synchronized Run submit(Submission submission, int limit, MultipleAgentSettings teamSettings) {
        if (closed) {
            throw new IllegalStateException("Codex coordinator is closed");
        }
        int allowed = PreferenceConstants.effectiveMaxParallelTurns(limit);
        if (runningCount >= allowed) {
            throw new IllegalStateException("Parallel Codex limit reached (" + runningCount + "/"
                    + allowed + "). The prompt was not sent.");
        }
        if (submission.previousThreadId() != null
                && runningForThread(submission.previousThreadId()) != null) {
            throw new IllegalStateException("The selected thread is already running; open a new thread instead.");
        }
        // A supplier pinned to the submission's scope prevents an unrelated thread's
        // Working-project change from reconnecting/killing this process.
        Worker worker = (teamSettings == null ? workerFactory : teamWorkerFactory).apply(submission.scope());
        Run run = new Run(submission, worker, teamSettings == null ? Role.PRIMARY : Role.LEAD, null);
        if (teamSettings != null) {
            run.team = teams.createTeam(run, teamSettings);
        }
        runs.put(run.localId, run);
        runningCount++;
        trimHistory();
        worker.addListener(new WorkerListener(run));
        return run;
    }

    /**
     * Admits a team member. It does NOT use the ordinary parallel-turn slot;
     * {@link MultipleAgentCoordinator} owns admission for WORKER runs.
     */
    synchronized Run submitChild(Run parent, Submission submission, Role role) {
        if (closed) {
            throw new IllegalStateException("Codex coordinator is closed");
        }
        if (parent == null || parent.role != Role.LEAD || (role != Role.WORKER && role != Role.ADVISOR)) {
            throw new IllegalArgumentException("Only a MULTIPLE lead can admit worker/advisor runs");
        }
        if (parent.finished.get() || parent.stopRequested.get()) {
            throw new IllegalStateException("The MULTIPLE lead has already finished");
        }
        Worker worker = teamWorkerFactory.apply(submission.scope());
        Run run = new Run(submission, worker, role, parent);
        runs.put(run.localId, run);
        trimHistory();
        worker.addListener(new WorkerListener(run));
        return run;
    }

    /** Appends a replayable local event to a run's journal and presents it to observers. */
    void publishLocalEvent(Run run, String method, Map<String, Object> params) {
        if (run == null || method == null) return;
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>(params == null ? Map.of() : params);
        payload.putIfAbsent("threadId", run.threadId == null ? "" : run.threadId);
        RunEventJournal.Event event = run.journal.record(method, payload);
        for (Observer observer : observers) {
            try {
                if (event != null) observer.onRunEvent(run, event);
                else observer.onRunNotification(run, method, payload);
            } catch (RuntimeException error) {
                CodexPlugin.logError("Codex local event observer failed", error);
            }
        }
    }

    /** Status-line update for a run (for example team progress on the lead). */
    void publishStatus(Run run, String status) {
        if (run == null || status == null || run.finished.get()) return;
        run.diagnostic = status;
        notifyRunStatus(run, status);
    }

    /** Called only after the View has selected and rendered the new run. */
    void start(Run run) {
        if (run == null || run.finished.get() || !run.launched.compareAndSet(false, true)) {
            return;
        }
        if (run.stopRequested.get()) {
            finish(run, new TurnStoppedBeforeStart());
        } else {
            try {
                launch(run);
            } catch (RuntimeException error) {
                finish(run, error);
            }
        }
    }

    /**
     * Roll back an admitted run whose View failed before start(). Claiming the
     * launch flag prevents a delayed start from resurrecting this failed send.
     * Never abort an already launched worker or an unrelated background turn.
     */
    void abortBeforeStart(Run run, Throwable failure) {
        if (run == null || !run.launched.compareAndSet(false, true)) {
            return;
        }
        finish(run, failure == null
                ? new IllegalStateException("Codex send preparation failed") : failure);
    }

    private void trimHistory() {
        if (runs.size() <= 128) {
            return;
        }
        var it = runs.values().iterator();
        while (runs.size() > 96 && it.hasNext()) {
            Run oldest = it.next();
            if (!oldest.busy()) {
                it.remove();
            }
        }
    }

    private void launch(Run run) {
        Submission input = run.submission;
        CompletableFuture<ThreadSession> prepared = run.worker.connect()
                .thenCompose(ignored -> input.previousThreadId() == null
                        ? run.worker.startThreadSession(input.cwd(), input.model(),
                                input.dynamicTools(), input.scope(), input.serviceTier())
                        : run.worker.resumeThreadSession(
                                input.previousThreadId(), input.model(), input.scope()));
        prepared.thenCompose(session -> {
            if (run.finished.get() || run.stopRequested.get()) {
                return CompletableFuture.failedFuture(new TurnStoppedBeforeStart());
            }
            if (session == null || session.thread() == null
                    || session.thread().id() == null || session.thread().id().isBlank()) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Codex returned no thread ID"));
            }
            if (input.previousThreadId() != null && !input.previousThreadId().equals(session.thread().id())) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        "Codex resumed a different thread. The prompt was not sent."));
            }
            run.initialThread = session.thread();
            run.threadId = session.thread().id();
            synchronized (this) {
                if (closed || run.finished.get() || run.stopRequested.get()) {
                    return CompletableFuture.failedFuture(new TurnStoppedBeforeStart());
                }
                if (input.previousThreadId() == null || sessionThreads.containsKey(run.threadId)) {
                    var old = sessionThreads.get(run.threadId);
                    sessionThreads.put(run.threadId, new jp.updateit.editroom.mcchappy.core.ThreadHistoryPage.Entry(
                            run.threadId, old == null ? run.title() : old.title(),
                            run.createdAt(), input.model(), input.effort()));
                }
            }
            for (Observer observer : observers) {
                synchronized (run.lifecycleLock) {
                    if (run.finished.get() || run.stopRequested.get()) {
                        return CompletableFuture.failedFuture(new TurnStoppedBeforeStart());
                    }
                    try {
                        observer.onRunReady(run, session);
                    } catch (RuntimeException error) {
                        // A disposed/broken View must not abort thread/start -> turn/start.
                        CodexPlugin.logError("Codex ready observer failed", error);
                    }
                }
            }
            if (run.stopRequested.get() || run.finished.get()) {
                return CompletableFuture.failedFuture(new TurnStoppedBeforeStart());
            }
            // Official thread/compact/start has no prompt and returns a bare
            // acknowledgement. Its actual turn ID/status arrive via notifications.
            // Never send /compact to turn/start as natural-language instruction.
            if ("compact".equals(input.mode())) {
                return run.worker.compactThread(run.threadId).thenApply(result -> {
                    if (!run.finished.get() && !run.stopped() && run.state == State.STARTING) {
                        run.state = State.RUNNING;
                        run.diagnostic = "Compacting Codex context";
                        notifyRunStatus(run, run.diagnostic);
                    }
                    return result;
                });
            }
            CompletableFuture<Void> preparation = CompletableFuture.completedFuture(null);
            for (Observer observer : observers) {
                preparation = preparation.thenCompose(ignored -> {
                    synchronized (run.lifecycleLock) {
                        if (run.finished.get() || run.stopRequested.get()) {
                            return CompletableFuture.failedFuture(new TurnStoppedBeforeStart());
                        }
                        return observer.prepareTurn(run);
                    }
                });
            }
            return preparation.thenCompose(ignored -> {
                synchronized (run.lifecycleLock) {
                    if (run.finished.get() || run.stopRequested.get()) {
                        return CompletableFuture.failedFuture(new TurnStoppedBeforeStart());
                    }
                    return run.worker.startTurn(run.threadId, input.message(), input.cwd(),
                            input.model(), input.effort(), input.mode(), input.scope(), input.serviceTier());
                }
            })
                    .thenApply(result -> {
                        String id = JsonValues.nestedString(result, "turn", "id");
                        if (id != null && !id.isBlank()) {
                            run.turnId = id;
                            run.hasStartedTurn = true;
                            requestInterruptIfReady(run);
                        }
                        synchronized (run.lifecycleLock) {
                            if (!run.finished.get() && !run.stopped()
                                    && run.state == State.STARTING) {
                                // Do not depend on the optional turn/started
                                // notification, but never race terminal state.
                                run.state = State.RUNNING;
                                run.diagnostic = "Codex is working";
                                notifyRunStatus(run, run.diagnostic);
                            }
                        }
                        return result;
                    });
        }).whenComplete((result, error) -> {
            if (error != null) {
                finish(run, unwrap(error));
            }
        });
    }

    private void resumeAfterCapacity(Run run) {
        if (run.finished.get() || run.stopRequested.get() || run.state != State.RETRYING) return;
        try {
            Submission input = run.submission;
            run.worker.startTurn(run.threadId, CAPACITY_CONTINUATION, input.cwd(),
                    run.currentModel, run.currentEffort, input.mode(), input.scope(), run.currentServiceTier)
                    .whenComplete((result, error) -> {
                        if (error != null) {
                            finish(run, unwrap(error));
                            return;
                        }
                        if (run.finished.get()) return;
                        String id = JsonValues.nestedString(result, "turn", "id");
                        if (id != null && !id.isBlank()) {
                            run.turnId = id;
                            run.hasStartedTurn = true;
                            requestInterruptIfReady(run);
                        }
                        if (!run.stopRequested.get() && run.state == State.RETRYING) {
                            run.state = State.RUNNING;
                            run.diagnostic = "Codex resumed after temporary model capacity error";
                            notifyRunStatus(run, run.diagnostic);
                        }
                    });
        } catch (RuntimeException error) {
            finish(run, error);
        }
    }

    CompletableFuture<Map<String, Object>> steer(Run run, String instruction) {
        if (run == null || !run.busy() || run.finishing() || run.stopped() || run.state != State.RUNNING
                || run.threadId == null || run.turnId == null) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Codex must have an active RUNNING turn to accept /steer"));
        }
        if ("compact".equals(run.submission.mode())) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Context compaction cannot accept steering instructions"));
        }
        if (instruction == null || instruction.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Empty steering instruction"));
        }
        // Capture both IDs atomically as a request precondition. The App Server
        // validates expectedTurnId before accepting the text; do not retry a
        // failure as turn/start because that could duplicate side effects.
        return run.worker.steerTurn(run.threadId, run.turnId, instruction);
    }

    /**
     * Explicit opt-in for the experimental turn/settings/update RPC. The
     * expected turn is captured before the asynchronous call: a late response
     * must not mutate a different retry or completed turn's settings.
     */
    CompletableFuture<Map<String, Object>> updateRunningTurnSettings(
            Run run, String model, String effort, String tier) {
        if (run == null || !run.busy() || run.stopped() || run.state != State.RUNNING
                || run.threadId == null || run.turnId == null) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Codex must have a RUNNING turn to apply live settings"));
        }
        if ("compact".equals(run.submission.mode())) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Context compaction does not accept live model settings"));
        }
        String expectedId = run.turnId;
        return run.worker.updateRunningTurnSettings(
                run.threadId, expectedId, model, effort, tier)
                .thenCompose(result -> {
                    if (!"applied".equals(JsonValues.string(result.get("status")))) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                                "Codex did not apply live turn settings: " + result.get("status")));
                    }
                    synchronized (run) {
                        if (run.finished.get() || run.stopRequested.get()
                                || run.state != State.RUNNING || !expectedId.equals(run.turnId)) {
                            return CompletableFuture.failedFuture(new IllegalStateException(
                                    "Turn ended before the settings acknowledgement could be applied"));
                        }
                        if (model != null && !model.isBlank()) run.currentModel = model;
                        if (effort != null && !effort.isBlank()) run.currentEffort = effort;
                        run.currentServiceTier = "priority".equals(tier) ? "priority" : null;
                    }
                    return CompletableFuture.completedFuture(result);
                });
    }

    void stop(Run run) {
        if (run == null) return;
        MultipleAgentCoordinator.Team ownedTeam = run.team;
        if (ownedTeam != null) {
            // The lead's Stop stops every worker, the advisor and the queue.
            ownedTeam.stopAll("The lead agent was stopped");
        }
        synchronized (run.lifecycleLock) {
            // busy() also includes final evidence collection. Its producer is
            // already stopped, so preserve the established terminal state.
            if (run.finished.get() || !run.stopRequested.compareAndSet(false, true)) return;
            run.state = State.STOPPING;
            run.diagnostic = "Stopping Codex";
        }
        if (run.turnId == null) {
            // A missing turn ID may never arrive (hanging thread/start or turn/start).
            // This Run owns its process, so closing ONLY this worker is a safe,
            // immediate cancellation that never interrupts other active threads.
            finish(run, new TurnStoppedBeforeStart());
            return;
        }
        try {
            stopScheduler.schedule(STOP_ESCALATION_MILLIS, () -> {
                if (run.busy() && run.stopped()) {
                    // Dropped turn/completed, blocked tools, or an unresponsive process:
                    // release the UI slot and kill only this Run's dedicated worker.
                    finish(run, new TurnStoppedBeforeStart());
                }
            });
        } catch (RuntimeException scheduleFailure) {
            finish(run, scheduleFailure);
            return;
        }
        requestInterruptIfReady(run);
    }

    private void requestInterruptIfReady(Run run) {
        String id = run.turnId;
        String thread = run.threadId;
        if (!run.stopRequested.get() || id == null || thread == null || !run.busy()
                || !run.interruptSent.compareAndSet(false, true)) {
            return;
        }
        try {
            run.worker.interrupt(thread, id).whenComplete((ignored, error) -> {
                if (error != null && run.busy()) {
                    CodexPlugin.logError("Unable to interrupt Codex thread " + thread, unwrap(error));
                    // A rejected RPC is not a reason to keep STOPPING forever.
                    finish(run, new TurnStoppedBeforeStart());
                }
            });
        } catch (RuntimeException interruptFailure) {
            CodexPlugin.logError("Unable to interrupt Codex thread " + thread, interruptFailure);
            finish(run, new TurnStoppedBeforeStart());
        }
    }

    private void finish(Run run, Throwable failure) {
        run.svnCalls.cancelAll();
        List<Observer> completionObservers;
        synchronized (run.lifecycleLock) {
            if (!run.finished.compareAndSet(false, true)) return;
            pendingCompletions.add(run.completion);
            // close() may detach observers immediately after it sees finished.
            // Take ownership of the final callbacks in the same critical section.
            completionObservers = List.copyOf(observers);
        }
        // A closed process cannot keep pending interactive JSON-RPC requests alive.
        List<PendingRequest> pending;
        synchronized (run.pendingRequestsLock) {
            pending = List.copyOf(run.pendingRequests);
        }
        for (PendingRequest request : pending) {
            request.response.complete(Map.of("decision", "decline"));
        }
        MultipleAgentCoordinator.Team ownedTeam = run.team;
        if (ownedTeam != null) {
            // A lead that ends (normally or abnormally) cannot integrate further
            // results: stop its workers/advisor so no orphan process survives.
            ownedTeam.leadFinished(failure);
        }
        run.elapsedMillis = run.elapsedMillis();
        run.failure = failure instanceof TurnStoppedBeforeStart ? null : failure;
        run.state = failure == null ? (run.stopped() ? State.STOPPED : State.COMPLETED)
                : failure instanceof TurnStoppedBeforeStart ? State.STOPPED
                : failure instanceof ModelCapacityPaused ? State.PAUSED : State.FAILED;
        run.diagnostic = run.state == State.PAUSED
                ? "Model capacity unavailable; paused. Continue this thread when ready."
                : run.state == State.FAILED
                ? (run.hasStartedTurn ? "Turn failed: " : "Send failed: ")
                        + (failure.getMessage() == null ? "unknown error" : failure.getMessage())
                : run.state.toString();
        // Stop the process before reading final bytes, and retain its parallel
        // slot until the scan is finished. A next request on this thread must
        // not mutate files while the previous request's after-image is captured.
        try { run.worker.close(); }
        catch (RuntimeException error) { CodexPlugin.logError("Codex worker close failed", error); }
        CompletableFuture<Void> collection = CompletableFuture.completedFuture(null);
        for (Observer observer : completionObservers) {
            collection = collection.thenCompose(ignored -> {
                try { return observer.prepareRunFinished(run, run.failure); }
                catch (RuntimeException error) {
                    CodexPlugin.logError("Codex final collection failed", error);
                    return CompletableFuture.completedFuture(null);
                }
            }).exceptionally(error -> {
                CodexPlugin.logError("Codex final collection failed", unwrap(error));
                return null;
            });
        }
        collection.whenComplete((ignored, error) -> {
            synchronized (this) {
                run.completionReady = true;
                if (run.role == Role.PRIMARY || run.role == Role.LEAD) {
                    runningCount = Math.max(0, runningCount - 1);
                }
            }
            for (Observer observer : completionObservers) {
                try { observer.onRunFinished(run, run.failure); }
                catch (RuntimeException observerError) {
                    CodexPlugin.logError("Codex completion observer failed", observerError);
                }
            }
            synchronized (run) { run.approvalFileItems.clear(); }
            run.completion.complete(null);
            pendingCompletions.remove(run.completion);
        });
    }

    CompletableFuture<Void> pendingCompletions() {
        return CompletableFuture.allOf(pendingCompletions.toArray(CompletableFuture<?>[]::new));
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    @Override
    public void close() {
        List<Run> closingRuns;
        synchronized (this) {
            closed = true;
            closingRuns = new ArrayList<>(runs.values());
        }
        teams.close();
        // Do not hold the coordinator monitor while taking lifecycleLock:
        // ready observers and completion callbacks can consult this coordinator.
        for (Run run : closingRuns) {
            synchronized (run.lifecycleLock) {
                if (run.finished.get()) continue;
                run.stopRequested.set(true);
            }
            finish(run, new TurnStoppedBeforeStart());
        }
        synchronized (this) {
            runs.clear();
            sessionThreads.clear();
            runningCount = 0;
            observers.clear();
        }
    }

    private static final class ModelCapacityPaused extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        ModelCapacityPaused(String detail) { super(detail); }
    }

    private final class WorkerListener implements CodexUiService.Listener {
        private final Run run;

        private WorkerListener(Run run) {
            this.run = run;
        }

        @Override
        public void onNotification(String method, Map<String, Object> params) {
            if (run.finished.get()) {
                return;
            }
            String sourceId = JsonValues.string(params.get("threadId"));
            if (sourceId != null && run.threadId != null && !run.threadId.equals(sourceId)) {
                return;
            }
            // Capacity continuation creates a distinct turn on the same thread.
            // Late deltas, item completions or errors from older completed turns
            // must not contaminate the currently active attempt or its replay.
            String eventTurnId = JsonValues.string(params.get("turnId"));
            if (eventTurnId != null && (method.startsWith("item/")
                    || "error".equals(method) || "turn/diff/updated".equals(method))) {
                synchronized (run.completedTurnIds) {
                    if (run.completedTurnIds.contains(eventTurnId)) return;
                }
                // The first item may arrive before turn/start responds, and
                // turn/started is optional. Keep the authoritative live ID so
                // a subsequent process failure still owns its result block.
                if (run.turnId == null && !eventTurnId.isBlank()
                        && (run.state == State.STARTING || run.state == State.RETRYING)
                        && (method.startsWith("item/") || "turn/diff/updated".equals(method))) {
                    run.turnId = eventTurnId;
                    run.hasStartedTurn = true;
                }
            }
            if ("turn/started".equals(method)) {
                String turn = JsonValues.nestedString(params, "turn", "id");
                synchronized (run.completedTurnIds) {
                    if (turn != null && run.completedTurnIds.contains(turn)) return;
                }
                // A delayed turn/started from a previous attempt must not
                // replace the ID of the currently-running retry.
                if (turn != null && run.turnId != null && !run.turnId.equals(turn)
                        && run.state != State.STARTING && run.state != State.RETRYING) return;
                if (turn != null) {
                    run.turnId = turn;
                    run.hasStartedTurn = true;
                }
                run.lastServerError = Map.of();
                if (!run.stopped()) {
                    run.state = State.RUNNING;
                }
                requestInterruptIfReady(run);
            }
            if ("error".equals(method)) {
                Map<String, Object> nested = JsonValues.object(params.get("error"));
                run.lastServerError = nested.isEmpty() ? new LinkedHashMap<>(params) : nested;
            }
            if ("item/started".equals(method) || "item/completed".equals(method)) {
                if (isSideEffectCandidate(JsonValues.nestedString(params, "item", "type"))) {
                    run.mayHaveSideEffects = true;
                }
                if ("item/completed".equals(method) && isFinalAnswerItem(
                        JsonValues.object(params.get("item")))) {
                    run.finalAnswerEmitted = true;
                }
                if ("item/completed".equals(method)
                        && "agentMessage".equals(JsonValues.nestedString(params, "item", "type"))) {
                    String text = JsonValues.nestedString(params, "item", "text");
                    if (text != null && !text.isBlank()) run.lastAgentMessage = text;
                }
            }
            if ("item/commandExecution/outputDelta".equals(method)
                    || "item/mcpToolCall/progress".equals(method)) {
                run.mayHaveSideEffects = true;
            }
            if ("serverRequest/resolved".equals(method)) {
                resolvePendingRequest(run, params.get("requestId"));
            }
            if ("item/started".equals(method) || "item/completed".equals(method)) {
                run.retainApprovalFileItem(params);
            }
            boolean retryCapacity = false;
            boolean terminalCapacity = false;
            long retryDelay = 0;
            String failureDetail = null;
            String completedId = null;
            if ("turn/completed".equals(method)) {
                completedId = JsonValues.nestedString(params, "turn", "id");
                if (completedId != null) {
                    synchronized (run.completedTurnIds) {
                        if (!run.completedTurnIds.add(completedId)) return;
                        while (run.completedTurnIds.size() > 32) {
                            run.completedTurnIds.remove(run.completedTurnIds.iterator().next());
                        }
                    }
                    // An old attempt's completion is not the active retry's
                    // completion; it must not release the worker's slot.
                    if (run.turnId != null && !completedId.equals(run.turnId)) return;
                }
                // A stale terminal snapshot must be rejected *before* inspecting
                // its items, or an old final answer can taint a newer retry.
                for (Object rawItem : JsonValues.array(
                        JsonValues.object(params.get("turn")).get("items"))) {
                    if (isFinalAnswerItem(JsonValues.object(rawItem))) {
                        run.finalAnswerEmitted = true;
                        break;
                    }
                }
                String completedStatus = JsonValues.nestedString(params, "turn", "status");
                if ("failed".equalsIgnoreCase(completedStatus) || "error".equalsIgnoreCase(completedStatus)) {
                    Map<String, Object> error = JsonValues.object(
                            JsonValues.object(params.get("turn")).get("error"));
                    if (error.isEmpty()) error = run.lastServerError;
                    terminalCapacity = isModelCapacityFailure(error);
                    failureDetail = JsonValues.string(error.get("message"));
                    if (terminalCapacity && !run.stopped() && !run.mayHaveSideEffects
                            && !"compact".equals(run.submission.mode())
                            && !run.finalAnswerEmitted && !run.needsUserInput()
                            && run.capacityRetryCount < CAPACITY_MAX_RETRIES) {
                        retryCapacity = true;
                        int retryIndex = run.capacityRetryCount++;
                        long baseline = CAPACITY_BACKOFF_MILLIS[retryIndex];
                        retryDelay = baseline + ThreadLocalRandom.current().nextLong(300L);
                        run.state = State.RETRYING;
                        run.turnId = null; // Stop during backoff closes only this worker.
                        run.interruptSent.set(false);
                        run.diagnostic = "Model at capacity; retrying " + run.capacityRetryCount
                                + "/" + CAPACITY_MAX_RETRIES + " in ~"
                                + Math.max(1L, retryDelay / 1000L) + "s (same model)";
                    }
                }
                if (completedId != null) run.lastCompletedTurnId = completedId;
            }
            RunEventJournal.Event event = run.journal.record(method, params);
            for (Observer observer : observers) {
                try {
                    if (event != null) observer.onRunEvent(run, event);
                    else observer.onRunNotification(run, method, params);
                } catch (RuntimeException error) {
                    CodexPlugin.logError("Codex notification observer failed", error);
                }
            }
            if ("turn/completed".equals(method)) {
                if (retryCapacity) {
                    notifyRunStatus(run, run.diagnostic);
                    try {
                        retryScheduler.schedule(retryDelay, () -> resumeAfterCapacity(run));
                    } catch (RuntimeException error) {
                        finish(run, error);
                    }
                    return;
                }
                String status = JsonValues.nestedString(params, "turn", "status");
                if (completedId == null || completedId.isBlank()) {
                    finish(run, new IllegalStateException(
                            "Invalid Codex turn/completed notification: missing turn ID"));
                } else if (terminalCapacity) {
                    String detail = failureDetail == null || failureDetail.isBlank()
                            ? "Selected model is at capacity. Please try again later."
                            : failureDetail;
                    if (run.finalAnswerEmitted) {
                        detail += " Codex had already emitted a final answer; no automatic "
                                + "continuation was started to avoid duplicate output.";
                    }
                    finish(run, new ModelCapacityPaused(detail));
                } else if ("failed".equalsIgnoreCase(status)) {
                    String detail = failureDetail;
                    if (detail == null || detail.isBlank()) detail =
                            JsonValues.nestedString(params, "turn", "error", "message");
                    finish(run, new IllegalStateException(detail == null || detail.isBlank()
                            ? "Codex reported a failed turn" : "Codex turn failed: " + detail));
                } else if ("interrupted".equalsIgnoreCase(status)) {
                    finish(run, run.stopped() ? null : new IllegalStateException(
                            "Codex turn was interrupted unexpectedly"));
                } else if ("completed".equalsIgnoreCase(status)) {
                    finish(run, null);
                } else {
                    // Official TurnStatus also includes inProgress for snapshots,
                    // but ONLY completed is successful in turn/completed.
                    finish(run, new IllegalStateException(
                            "Unexpected Codex turn/completed status: " + status));
                }
            }
        }

        @Override
        public CompletableFuture<Object> onServerRequest(ServerRequest request) {
            // A live tool/approval may mutate the workspace. Never auto replay a
            // turn that reached an unknown or effectful server request.
            run.mayHaveSideEffects = true;
            if (run.finished.get()) {
                return CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }
            // Team tools are dispatched before any View/Eclipse handler so the
            // generic "unknown namespace" path can never swallow them.
            if (TeamTools.handles(request)) {
                MultipleAgentCoordinator.Team ownedTeam = run.team;
                if (ownedTeam == null) {
                    return CompletableFuture.completedFuture(TeamTools.failure(
                            "codex_team tools are available only to the MULTIPLE lead agent"));
                }
                return ownedTeam.handleTool(request);
            }
            Map<String, Object> trusted = TrustedToolApprovals.automaticResponse(request);
            if (trusted != null) {
                return CompletableFuture.completedFuture(trusted);
            }
            Map<String, Object> safeReadApproval = WorkspaceReadCommandApprovals.automaticResponse(
                    request, run.submission.scope());
            if (safeReadApproval != null) {
                return CompletableFuture.completedFuture(safeReadApproval);
            }
            if (SvnToolCalls.handles(request)) {
                return SvnToolCalls.handle(run.submission.scope(), run.submission.svnCommitAllowed(), run.svnCalls, request);
            }
            if (WorkspaceReadTools.handles(request)) {
                String tool = JsonValues.string(request.params().get("tool"));
                Map<String, Object> args = JsonValues.object(request.params().get("arguments"));
                return CompletableFuture.supplyAsync(() -> WorkspaceReadTools.execute(
                        run.submission.scope(), tool, args, FileChangeSupport::workspaceCharset, FileChangeSupport::explicitWorkspaceCharset));
            }
            if (WorkspaceEditTools.handles(request)) {
                Map<String, Object> outOfScope = teams.editGuard(run, request);
                if (outOfScope != null) return CompletableFuture.completedFuture(outOfScope);
                String tool = JsonValues.string(request.params().get("tool"));
                Map<String, Object> args = JsonValues.object(request.params().get("arguments"));
                return CompletableFuture.supplyAsync(() -> WorkspaceEditTools.execute(
                        run.submission.scope(), tool, args, FileChangeSupport::workspaceCharset, FileChangeSupport::explicitWorkspaceCharset));
            }
            if (request != null && (RequestUserInputSupport.handles(request.method())
                    || "item/commandExecution/requestApproval".equals(request.method())
                    || "item/fileChange/requestApproval".equals(request.method()))) {
                // A new thread or hidden View must never reject another running
                // thread's interactive request. Queue it for that thread's owner.
                return awaitUserDecision(run, request);
            }
            CompletableFuture<Object> backgroundTool = BackgroundEclipseToolCalls.handle(
                    run.submission.scope(), request);
            if (backgroundTool != null) return backgroundTool;
            for (Observer observer : observers) {
                try {
                    CompletableFuture<Object> result = observer.onRunServerRequest(run, request);
                    if (result != null) return result;
                } catch (RuntimeException error) {
                    CodexPlugin.logError("Codex request observer failed", error);
                }
            }
            return CompletableFuture.completedFuture(Map.of("decision", "decline"));
        }

        @Override
        public void onStatus(String status) {
            synchronized (run.lifecycleLock) {
                // Closing the worker can emit a late connection/status update
                // while its saved comparisons are still being collected.
                if (run.finished.get()) return;
                if (status != null && run.state != State.RETRYING) {
                    run.diagnostic = status;
                }
            }
            if (!run.finished.get()) {
                if (status != null && status.startsWith("Disconnected (exit")) {
                    finish(run, new IllegalStateException(status));
                } else if (run.state != State.RETRYING) {
                    notifyRunStatus(run, status);
                }
            }
        }

        @Override
        public void onError(String message, Throwable error) {
            finish(run, error == null ? new IllegalStateException(message) : error);
        }
    }

    private static final class TurnStoppedBeforeStart extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
