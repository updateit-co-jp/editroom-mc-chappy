package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.WorkspaceReadTools;

/**
 * MULTIPLE mode: teams of one lead, worker sub-agents and one read-only advisor.
 *
 * <p>Every team member is an ordinary {@link CodexTurnCoordinator.Run} (own
 * App Server process, approvals, stop escalation, journal). This class only
 * owns team state: the plug-in-wide worker pool (separate from the ordinary
 * parallel-turn limit), the task queue, dependency and path-scope reservation,
 * out-of-scope change detection and the advisor channel.
 *
 * <p>Locking: all team state is guarded by {@link #lock}. Never call a
 * synchronized {@link CodexTurnCoordinator} method, stop/steer a run, or publish
 * events while holding it.
 */
final class MultipleAgentCoordinator implements CodexTurnCoordinator.Observer, AutoCloseable {
    static final long PROGRESS_REVIEW_MILLIS = 60_000L;
    static final long ADVICE_WAIT_MILLIS = 240_000L;
    static final String TEAM_EVENT = "item/localTeamEvent";

    enum TaskStatus { QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED, CONFLICT, HELD }

    /**
     * Lifecycle of worker/advisor threads on the server, so they do not pollute
     * the user's normal history (see {@link MultipleChildThreadHousekeeping}).
     */
    interface ChildThreads {
        /** A child run obtained its server thread. Called once per thread ID; must not block. */
        void childThreadStarted(CodexTurnCoordinator.Run child, String threadId, String title);

        /** The team ended and every child run of it has finished. */
        CompletableFuture<Void> teamEnded(CodexTurnCoordinator.Run lead, List<String> childThreadIds);

        /** A child turn finished; its reply is shown under the lead turn that asked for it. */
        default void childTurnFinished(TeamTurnLink link) { }
    }

    private static final ChildThreads NO_CHILD_THREADS = new ChildThreads() {
        @Override public void childThreadStarted(CodexTurnCoordinator.Run child, String threadId, String title) { }
        @Override public CompletableFuture<Void> teamEnded(CodexTurnCoordinator.Run lead, List<String> ids) {
            return CompletableFuture.completedFuture(null);
        }
    };

    static final class Task {
        final String id;
        final String title;
        String instructions;
        final String context;
        final List<String> declaredPaths;
        final List<Path> scope;
        final boolean readOnly;
        final List<String> dependsOn;
        final String acceptance;
        TaskStatus status = TaskStatus.QUEUED;
        String detail = "";
        String result = "";
        CodexTurnCoordinator.Run run;
        boolean slotHeld;
        boolean cancelRequested;
        /** Set when a scope violation stopped the worker; final status is applied on completion. */
        String conflict;
        boolean reported = true; // Nothing to report until it finishes.
        int attempts;
        int activity;
        long elapsedMillis;
        final LinkedHashSet<String> changedPaths = new LinkedHashSet<>();

        Task(String id, String title, String instructions, String context, List<String> declaredPaths,
                List<Path> scope, boolean readOnly, List<String> dependsOn, String acceptance) {
            this.id = id;
            this.title = title;
            this.instructions = instructions;
            this.context = context;
            this.declaredPaths = List.copyOf(declaredPaths);
            this.scope = List.copyOf(scope);
            this.readOnly = readOnly;
            this.dependsOn = List.copyOf(dependsOn);
            this.acceptance = acceptance;
        }

        boolean active() { return status == TaskStatus.QUEUED || status == TaskStatus.RUNNING; }

        boolean finished() {
            return status == TaskStatus.COMPLETED || status == TaskStatus.FAILED
                    || status == TaskStatus.CANCELLED || status == TaskStatus.CONFLICT;
        }
    }

    private final CodexTurnCoordinator coordinator;
    private final CodexTurnCoordinator.RetryScheduler scheduler;
    private final Object lock = new Object();
    /** Admission order across ALL teams; FIFO keeps the shared pool fair. */
    private final ArrayList<Team> teams = new ArrayList<>();
    private final HashMap<String, Task> tasksByRun = new HashMap<>();
    private int runningWorkers;
    private boolean closed;
    private volatile ChildThreads childThreads = NO_CHILD_THREADS;

    MultipleAgentCoordinator(CodexTurnCoordinator coordinator, CodexTurnCoordinator.RetryScheduler scheduler) {
        this.coordinator = java.util.Objects.requireNonNull(coordinator, "coordinator");
        this.scheduler = java.util.Objects.requireNonNull(scheduler, "scheduler");
    }

    void setChildThreads(ChildThreads childThreads) {
        this.childThreads = childThreads == null ? NO_CHILD_THREADS : childThreads;
    }

    int runningWorkers() {
        synchronized (lock) {
            return runningWorkers;
        }
    }

    Team createTeam(CodexTurnCoordinator.Run lead, MultipleAgentSettings settings) {
        Team team = new Team(lead, settings == null ? MultipleAgentSettings.defaults() : settings);
        synchronized (lock) {
            if (closed) throw new IllegalStateException("Codex coordinator is closed");
            teams.add(team);
        }
        scheduleProgressReview(team);
        return team;
    }

    /** Team owned by a worker/advisor run, otherwise null. */
    Team teamOf(CodexTurnCoordinator.Run run) {
        CodexTurnCoordinator.Run lead = run == null ? null
                : run.role() == CodexTurnCoordinator.Role.LEAD ? run : run.parentRun();
        return lead == null ? null : lead.team();
    }

    /** Task executed by a worker run, otherwise null. */
    Task taskOf(CodexTurnCoordinator.Run run) {
        if (run == null) return null;
        synchronized (lock) {
            return tasksByRun.get(run.localId());
        }
    }

    // ---------------------------------------------------------------- Observer

    @Override
    public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) {
        if (run == null || (run.role() != CodexTurnCoordinator.Role.WORKER
                && run.role() != CodexTurnCoordinator.Role.ADVISOR)) return;
        Team team = teamOf(run);
        String threadId = run.threadId();
        if (team == null || threadId == null || threadId.isBlank()) return;
        synchronized (lock) {
            if (!team.childThreadIds.add(threadId)) return; // The advisor resumes its thread.
        }
        String title = run.role() == CodexTurnCoordinator.Role.ADVISOR
                ? "[Advisor] " + team.lead.title() : run.title();
        try {
            childThreads.childThreadStarted(run, threadId, title);
        } catch (RuntimeException error) {
            CodexPlugin.logError("MULTIPLE child thread registration failed", error);
        }
    }
    @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) { }
    @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
    @Override public CompletableFuture<Object> onRunServerRequest(CodexTurnCoordinator.Run run, ServerRequest request) {
        return null;
    }

    @Override
    public void onRunNotification(CodexTurnCoordinator.Run run, String method, Map<String, Object> params) {
        if (run == null || run.role() != CodexTurnCoordinator.Role.WORKER || params == null) return;
        boolean fileItem = ("item/started".equals(method) || "item/completed".equals(method))
                && "fileChange".equals(JsonValues.nestedString(params, "item", "type"));
        if ("item/completed".equals(method)) {
            synchronized (lock) {
                Task task = tasksByRun.get(run.localId());
                if (task != null) task.activity++;
            }
        }
        if (!fileItem) return;
        ArrayList<String> paths = new ArrayList<>();
        for (Object raw : JsonValues.array(JsonValues.object(params.get("item")).get("changes"))) {
            String path = JsonValues.string(JsonValues.object(raw).get("path"));
            if (path != null && !path.isBlank()) paths.add(path);
        }
        String violation = null;
        Task task;
        synchronized (lock) {
            task = tasksByRun.get(run.localId());
            if (task == null || task.status != TaskStatus.RUNNING || task.conflict != null) return;
            for (String raw : paths) {
                Path changed = resolve(run.submission().scope(), raw);
                if (changed == null) continue;
                task.changedPaths.add(changed.toString());
                if (task.readOnly) {
                    violation = "read-only task changed " + raw;
                } else if (!task.scope.isEmpty() && !insideAny(changed, task.scope)) {
                    violation = "changed " + raw + " outside its declared paths " + task.declaredPaths;
                } else {
                    Task other = runningOwner(changed, task);
                    if (other != null) {
                        violation = "changed " + raw + " which belongs to running task " + other.id;
                    }
                }
                if (violation != null) break;
            }
            if (violation != null) {
                // Stay RUNNING (slot held) until the stopped worker really ends;
                // a retry before that would double-book the slot and the scope.
                task.conflict = violation;
                task.detail = "stopping: " + violation;
            }
        }
        if (violation != null) {
            Team team = teamOf(run);
            coordinator.stop(run); // Stops the worker; no automatic rollback.
            if (team != null) {
                team.event("conflict", task.id, violation);
                team.signalWaiters();
                team.requestReview("conflict in " + task.id, violation);
            }
        }
    }

    /**
     * Rejects eclipse_edit calls by a worker outside its declared paths before
     * the file is touched. Returns null when the edit may proceed.
     */
    Map<String, Object> editGuard(CodexTurnCoordinator.Run run, ServerRequest request) {
        if (run == null || run.role() == CodexTurnCoordinator.Role.PRIMARY
                || run.role() == CodexTurnCoordinator.Role.LEAD) {
            return null;
        }
        if (run.role() == CodexTurnCoordinator.Role.ADVISOR) {
            return TeamTools.failure("The advisor is read-only and cannot edit files.");
        }
        Map<String, Object> args = JsonValues.object(JsonValues.object(request.params()).get("arguments"));
        String raw = JsonValues.string(args.get("path"));
        synchronized (lock) {
            Task task = tasksByRun.get(run.localId());
            if (task == null) return null;
            if (task.readOnly) {
                return TeamTools.failure("Task " + task.id + " is read-only; describe the change in your final "
                        + "answer instead.");
            }
            if (task.scope.isEmpty() || raw == null || raw.isBlank()) return null;
            // Same resolution as eclipse_edit itself (project names, linked projects).
            if (insideAny(resolve(run.submission().scope(), raw), task.scope)) return null;
            return TeamTools.failure("Edit rejected: " + raw + " is outside task " + task.id
                    + "'s declared paths " + task.declaredPaths + ". Report the needed change in your final "
                    + "answer so the lead can assign it.");
        }
    }

    @Override
    public void close() {
        List<Team> snapshot;
        synchronized (lock) {
            closed = true;
            snapshot = List.copyOf(teams);
        }
        for (Team team : snapshot) team.stopAll("Eclipse is shutting down");
    }

    // ------------------------------------------------------------- scheduling

    /** Starts every runnable task the shared pool admits. Never call while holding {@link #lock}. */
    void pump() {
        ArrayList<Task> launches = new ArrayList<>();
        ArrayList<Runnable> events = new ArrayList<>();
        synchronized (lock) {
            if (closed) return;
            boolean poolFull = false;
            for (Team team : teams) {
                if (team.ended) continue;
                for (Task task : team.tasks.values()) {
                    if (task.status != TaskStatus.QUEUED) continue;
                    String blockedBy = null;
                    boolean waiting = false;
                    for (String dependency : task.dependsOn) {
                        Task required = team.tasks.get(dependency);
                        if (required == null) continue;
                        if (required.status == TaskStatus.COMPLETED) continue;
                        if (required.active()) {
                            waiting = true;
                        } else {
                            blockedBy = dependency + " " + required.status.name().toLowerCase(Locale.ROOT);
                        }
                    }
                    if (blockedBy != null) {
                        task.status = TaskStatus.HELD;
                        task.detail = "held: dependency " + blockedBy;
                        task.reported = false;
                        String heldId = task.id;
                        String heldBy = blockedBy;
                        events.add(() -> {
                            team.event("held", heldId, heldBy);
                            team.signalWaiters();
                        });
                        continue;
                    }
                    if (waiting || conflictsWithRunning(task)) continue;
                    if (poolFull || runningWorkers >= team.settings.maxWorkers()) {
                        poolFull = true; // FIFO: later tasks never overtake a waiting one.
                        continue;
                    }
                    runningWorkers++;
                    task.slotHeld = true;
                    task.status = TaskStatus.RUNNING;
                    task.detail = "starting";
                    task.attempts++;
                    launches.add(task);
                }
            }
        }
        events.forEach(Runnable::run);
        for (Task task : launches) launch(task);
        updateStatuses();
    }

    private void launch(Task task) {
        Team team = teamOfTask(task);
        if (team == null) {
            releaseFailed(null, task, "team no longer exists");
            return;
        }
        CodexTurnCoordinator.Run run;
        String leadTurnId = team.lead.turnId();
        try {
            run = coordinator.submitChild(team.lead, team.workerSubmission(task), CodexTurnCoordinator.Role.WORKER);
        } catch (RuntimeException error) {
            releaseFailed(team, task, "worker could not start: " + safe(error));
            return;
        }
        team.trackChild(run);
        synchronized (lock) {
            task.run = run;
            task.detail = "running";
            tasksByRun.put(run.localId(), task);
        }
        team.event("started", task.id, task.title,
                team.workerSettings.describe());
        String workerLabel = "Worker: " + task.title;
        run.completionFuture().whenComplete((ignored, error) -> {
            recordChildTurn(team.lead, run, leadTurnId, false, workerLabel);
            onWorkerFinished(team, task, run);
        });
        coordinator.start(run);
        if (team.ended) coordinator.stop(run); // The team ended while this worker was being admitted.
    }

    /**
     * Links a finished worker or advisor turn to the lead turn that requested it, so the
     * conversation view can show the reply later. Requires the child's thread and turn IDs.
     */
    private void recordChildTurn(CodexTurnCoordinator.Run lead, CodexTurnCoordinator.Run child,
            String leadTurnId, boolean advisor, String label) {
        if (lead == null || child == null) return;
        String leadThreadId = lead.threadId();
        String childThreadId = child.threadId();
        String childTurnId = child.turnId();
        if (leadThreadId == null || leadThreadId.isBlank() || childThreadId == null || childThreadId.isBlank()
                || childTurnId == null || childTurnId.isBlank()) {
            return;
        }
        try {
            childThreads.childTurnFinished(new TeamTurnLink(
                    leadThreadId, leadTurnId, childThreadId, childTurnId, advisor, label));
        } catch (RuntimeException error) {
            CodexPlugin.logError("MULTIPLE child turn link failed", error);
        }
    }

    private void releaseFailed(Team team, Task task, String detail) {
        synchronized (lock) {
            if (task.slotHeld) {
                task.slotHeld = false;
                runningWorkers = Math.max(0, runningWorkers - 1);
            }
            task.status = TaskStatus.FAILED;
            task.detail = detail;
            task.reported = false;
        }
        if (team != null) {
            team.event("finished", task.id, "FAILED", detail);
            team.signalWaiters();
        }
        pump();
    }

    private void onWorkerFinished(Team team, Task task, CodexTurnCoordinator.Run run) {
        String summary;
        synchronized (lock) {
            if (task.run != run) return; // A retry already replaced this attempt.
            if (task.slotHeld) {
                task.slotHeld = false;
                runningWorkers = Math.max(0, runningWorkers - 1);
            }
            tasksByRun.remove(run.localId());
            task.elapsedMillis = run.elapsedMillis();
            task.result = run.lastAgentMessage() == null ? "" : run.lastAgentMessage();
            if (task.status == TaskStatus.RUNNING) {
                if (task.conflict != null) {
                    task.status = TaskStatus.CONFLICT;
                    task.detail = task.conflict;
                } else if (task.cancelRequested) {
                    task.status = TaskStatus.CANCELLED;
                    task.detail = "cancelled by the lead";
                } else {
                    switch (run.state()) {
                    case COMPLETED -> {
                        task.status = TaskStatus.COMPLETED;
                        task.detail = "completed";
                    }
                    case STOPPED -> {
                        task.status = TaskStatus.CANCELLED;
                        task.detail = team.ended ? "stopped with the team" : "stopped by the user";
                    }
                    default -> {
                        task.status = TaskStatus.FAILED;
                        task.detail = run.diagnostic() == null ? "failed" : run.diagnostic();
                    }
                    }
                }
            }
            task.reported = false;
            summary = task.status.name() + (task.detail.isBlank() ? "" : " (" + task.detail + ")");
        }
        team.event("finished", task.id, summary,
                formatSeconds(task.elapsedMillis));
        team.signalWaiters();
        if (!team.ended) {
            team.requestReview("task " + task.id + " " + task.status.name().toLowerCase(Locale.ROOT),
                    "Result of " + task.id + " (" + task.title + "):\n"
                            + TeamPrompts.bounded(task.result, 6_000));
        }
        pump();
    }

    private void updateStatuses() {
        List<Team> snapshot;
        synchronized (lock) {
            snapshot = List.copyOf(teams);
        }
        for (Team team : snapshot) team.publishStatus();
    }

    private Team teamOfTask(Task task) {
        synchronized (lock) {
            for (Team team : teams) {
                if (team.tasks.get(task.id) == task) return team;
            }
        }
        return null;
    }

    /** Guarded by lock. */
    private boolean conflictsWithRunning(Task candidate) {
        if (candidate.readOnly) return false;
        for (Team team : teams) {
            for (Task running : team.tasks.values()) {
                if (running == candidate || running.status != TaskStatus.RUNNING || running.readOnly) continue;
                if (candidate.scope.isEmpty() || running.scope.isEmpty()) return true; // Unscoped edits run alone.
                for (Path a : candidate.scope) {
                    for (Path b : running.scope) {
                        if (a.startsWith(b) || b.startsWith(a)) return true;
                    }
                }
            }
        }
        return false;
    }

    /** Guarded by lock. Another running editing task whose declared scope contains path. */
    private Task runningOwner(Path path, Task self) {
        for (Team team : teams) {
            for (Task task : team.tasks.values()) {
                if (task != self && task.status == TaskStatus.RUNNING && !task.readOnly
                        && !task.scope.isEmpty() && insideAny(path, task.scope)) {
                    return task;
                }
            }
        }
        return null;
    }

    private void scheduleProgressReview(Team team) {
        try {
            scheduler.schedule(PROGRESS_REVIEW_MILLIS, () -> {
                if (team.ended) return;
                team.periodicReview();
                scheduleProgressReview(team);
            });
        } catch (RuntimeException error) {
            CodexPlugin.logError("Unable to schedule MULTIPLE progress review", error);
        }
    }

    /** Resolves exactly like eclipse_workspace / eclipse_edit; null for blank or invalid input. */
    static Path resolve(ProjectScope scope, String raw) {
        if (raw == null || raw.isBlank() || scope == null) return null;
        try {
            return WorkspaceReadTools.resolvePath(scope, raw.trim());
        } catch (IllegalArgumentException error) { // Includes InvalidPathException.
            return null;
        }
    }

    static boolean insideAny(Path path, List<Path> scope) {
        if (path == null) return false;
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        for (Path root : scope) {
            if (path.startsWith(root)) return true;
            if (windows && path.toString().toLowerCase(Locale.ROOT)
                    .startsWith(root.toString().toLowerCase(Locale.ROOT))) {
                String rest = path.toString().substring(root.toString().length());
                if (rest.isEmpty() || rest.startsWith("\\") || rest.startsWith("/")) return true;
            }
        }
        return false;
    }

    private static String formatSeconds(long millis) {
        return millis < 0 ? "" : (millis / 1000L) + "s";
    }

    private static String safe(Throwable error) {
        Throwable cause = error;
        while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause == null ? null : cause.getMessage();
        return message == null || message.isBlank() ? String.valueOf(cause) : message;
    }

    private static ProjectScope readOnlyScope(ProjectScope scope) {
        return new ProjectScope(scope.workspaceRoot(), List.of(), scope.restricted(),
                scope.allowOutsideWorkspaceReads(), scope.readableProjects())
                .withPermissionProfile(scope.permissionProfile());
    }

    // -------------------------------------------------------------------- Team

    /** One MULTIPLE run: the lead's tasks, advice and advisor channel. */
    final class Team {
        final String id = "team-" + UUID.randomUUID().toString().substring(0, 8);
        final CodexTurnCoordinator.Run lead;
        final MultipleAgentSettings settings;
        final MultipleAgentSettings.Resolved workerSettings;
        final MultipleAgentSettings.Resolved advisorSettings;
        // Guarded by MultipleAgentCoordinator.lock.
        private final LinkedHashMap<String, Task> tasks = new LinkedHashMap<>();
        private final ArrayList<String> undeliveredAdvice = new ArrayList<>();
        private final ArrayList<CompletableFuture<Void>> waiters = new ArrayList<>();
        private final LinkedHashSet<String> pendingReviewKinds = new LinkedHashSet<>();
        private final StringBuilder pendingNotes = new StringBuilder();
        private final ArrayList<CompletableFuture<String>> adviceWaiters = new ArrayList<>();
        private int nextTask = 1;
        private int nextAdvice = 1;
        private volatile boolean ended;
        private boolean planReviewed;
        private String advisorThreadId;
        private CodexTurnCoordinator.Run advisorRun;
        private boolean advisorFailed;
        private String lastReviewedSignature = "";
        /** Every worker attempt and advisor run, for archiving their threads when the team ends. */
        private final ArrayList<CodexTurnCoordinator.Run> children = new ArrayList<>();
        /** Server thread IDs already reported to {@link ChildThreads#childThreadStarted}. */
        private final java.util.HashSet<String> childThreadIds = new java.util.HashSet<>();
        /** Children captured by {@link #end}, archived once they have all finished. */
        private List<CodexTurnCoordinator.Run> childrenToArchive;

        private Team(CodexTurnCoordinator.Run lead, MultipleAgentSettings settings) {
            this.lead = lead;
            this.settings = settings;
            this.workerSettings = settings.worker(lead.submission().model(), lead.submission().effort(),
                    lead.submission().serviceTier());
            this.advisorSettings = settings.advisor(lead.submission().model(), lead.submission().effort(),
                    lead.submission().serviceTier());
        }

        boolean ended() { return ended; }

        List<Task> tasks() {
            synchronized (lock) {
                return List.copyOf(tasks.values());
            }
        }

        CompletableFuture<Object> handleTool(ServerRequest request) {
            Map<String, Object> params = JsonValues.object(request.params());
            String tool = JsonValues.string(params.get("tool"));
            Map<String, Object> args = JsonValues.object(params.get("arguments"));
            try {
                return switch (tool == null ? "" : tool) {
                case TeamTools.SUBMIT_TASKS -> CompletableFuture.completedFuture(submitTasks(args));
                case TeamTools.GET_TASKS -> CompletableFuture.completedFuture(TeamTools.success(report(null)));
                case TeamTools.AWAIT_TASKS -> awaitTasks(args);
                case TeamTools.SEND_TASK_MESSAGE -> sendTaskMessage(args);
                case TeamTools.CANCEL_TASK -> CompletableFuture.completedFuture(cancelTask(args));
                case TeamTools.RETRY_TASK -> CompletableFuture.completedFuture(retryTask(args));
                case TeamTools.REQUEST_ADVICE -> requestAdvice(args);
                default -> CompletableFuture.completedFuture(TeamTools.failure("Unknown codex_team tool: " + tool));
                };
            } catch (RuntimeException error) {
                return CompletableFuture.completedFuture(TeamTools.failure(safe(error)));
            }
        }

        // -------------------------------------------------------------- tools

        private Map<String, Object> submitTasks(Map<String, Object> args) {
            List<Object> rawTasks = JsonValues.array(args.get("tasks"));
            if (rawTasks.isEmpty() || rawTasks.size() > TeamTools.MAX_TASKS_PER_CALL) {
                return TeamTools.failure("tasks must contain 1-" + TeamTools.MAX_TASKS_PER_CALL + " entries");
            }
            ArrayList<Task> created = new ArrayList<>();
            boolean reviewPlan;
            synchronized (lock) {
                if (ended) return TeamTools.failure("The team has ended; no new tasks can be queued.");
                if (advisorFailed) {
                    return TeamTools.failure("The advisor is unavailable, so new delegation is on hold. "
                            + "Call request_advice to reconnect the advisor first.");
                }
                Map<String, String> keys = new HashMap<>();
                int next = nextTask;
                for (Object raw : rawTasks) {
                    Map<String, Object> spec = JsonValues.object(raw);
                    String title = oneLine(JsonValues.string(spec.get("title")), 80);
                    String instructions = JsonValues.string(spec.get("instructions"));
                    if (title.isBlank() || instructions == null || instructions.isBlank()) {
                        return TeamTools.failure("Every task needs a title and instructions; nothing was queued.");
                    }
                    String id = "T" + next++;
                    String key = JsonValues.string(spec.get("key"));
                    ArrayList<String> dependencies = new ArrayList<>();
                    for (Object dependency : JsonValues.array(spec.get("dependsOn"))) {
                        String name = JsonValues.string(dependency);
                        if (name == null || name.isBlank()) continue;
                        String resolved = keys.containsKey(name) ? keys.get(name)
                                : tasks.containsKey(name) ? name : null;
                        if (resolved == null) {
                            return TeamTools.failure("Task '" + title + "' depends on unknown task '" + name
                                    + "'. Use an existing ID or the key of an EARLIER task in this call; "
                                    + "nothing was queued.");
                        }
                        dependencies.add(resolved);
                    }
                    ArrayList<String> declared = new ArrayList<>();
                    ArrayList<Path> scope = new ArrayList<>();
                    for (Object rawPath : JsonValues.array(spec.get("paths"))) {
                        String value = JsonValues.string(rawPath);
                        Path path = resolve(lead.submission().scope(), value);
                        if (path == null) continue;
                        if (!lead.submission().scope().allowsWrite(path)) {
                            return TeamTools.failure("Path '" + value + "' of task '" + title + "' is outside "
                                    + "the writable Working projects; nothing was queued.");
                        }
                        declared.add(value.trim());
                        scope.add(path);
                    }
                    boolean readOnly = JsonValues.booleanValue(spec.get("readOnly"));
                    Task task = new Task(id, title, instructions.strip(),
                            JsonValues.string(spec.get("context")), declared, scope, readOnly, dependencies,
                            JsonValues.string(spec.get("acceptance")));
                    created.add(task);
                    if (key != null && !key.isBlank()) keys.put(key, id);
                }
                nextTask = next;
                for (Task task : created) tasks.put(task.id, task);
                reviewPlan = !planReviewed;
                planReviewed = true;
            }
            StringBuilder text = new StringBuilder("Queued ").append(created.size()).append(" task(s):\n");
            for (Task task : created) {
                text.append("- ").append(task.id).append(": ").append(task.title);
                if (!task.dependsOn.isEmpty()) text.append(" (after ").append(String.join(", ", task.dependsOn)).append(')');
                text.append(task.readOnly ? " [read-only]" : task.scope.isEmpty() ? " [unscoped: runs alone]"
                        : " paths=" + task.declaredPaths).append('\n');
                event("queued", task.id, task.title);
            }
            if (reviewPlan) {
                requestReview("plan (tasks were submitted without a prior plan review)", snapshot());
                text.append("The advisor is reviewing the split; its advice arrives via await_tasks.\n");
            }
            pump();
            return TeamTools.success(text.append("Call await_tasks to wait for results.").toString());
        }

        private CompletableFuture<Object> awaitTasks(Map<String, Object> args) {
            LinkedHashSet<String> targets = new LinkedHashSet<>();
            for (Object raw : JsonValues.array(args.get("taskIds"))) {
                String id = JsonValues.string(raw);
                if (id != null && !id.isBlank()) targets.add(id.trim());
            }
            long seconds = JsonValues.longValueOrDefault(args.get("timeoutSeconds"), TeamTools.DEFAULT_AWAIT_SECONDS);
            seconds = Math.max(1L, Math.min(TeamTools.MAX_AWAIT_SECONDS, seconds));
            CompletableFuture<Void> signal;
            synchronized (lock) {
                for (String id : targets) {
                    if (!tasks.containsKey(id)) {
                        return CompletableFuture.completedFuture(TeamTools.failure("Unknown task " + id));
                    }
                }
                if (ended || hasReportable(targets) || !hasActive(targets)) {
                    return CompletableFuture.completedFuture(TeamTools.success(reportLocked(targets)));
                }
                signal = new CompletableFuture<>();
                waiters.add(signal);
            }
            CompletableFuture<Void> bounded = signal.completeOnTimeout(null, seconds, TimeUnit.SECONDS);
            return bounded.thenApply(ignored -> {
                synchronized (lock) {
                    waiters.remove(signal);
                    return (Object) TeamTools.success(reportLocked(targets));
                }
            });
        }

        private CompletableFuture<Object> sendTaskMessage(Map<String, Object> args) {
            String id = JsonValues.string(args.get("taskId"));
            String message = JsonValues.string(args.get("message"));
            if (message == null || message.isBlank()) {
                return CompletableFuture.completedFuture(TeamTools.failure("message is required"));
            }
            CodexTurnCoordinator.Run target;
            synchronized (lock) {
                Task task = id == null ? null : tasks.get(id);
                if (task == null) return CompletableFuture.completedFuture(TeamTools.failure("Unknown task " + id));
                if (task.status == TaskStatus.QUEUED || task.status == TaskStatus.HELD) {
                    task.instructions = task.instructions + "\n\nAdditional instruction from the lead:\n" + message;
                    return CompletableFuture.completedFuture(TeamTools.success(
                            "Appended to " + id + "'s instructions; it applies when the task starts."));
                }
                if (task.status != TaskStatus.RUNNING || task.run == null) {
                    return CompletableFuture.completedFuture(TeamTools.failure(
                            id + " is " + task.status + "; use retry_task to run it again with new instructions."));
                }
                target = task.run;
            }
            return coordinator.steer(target, "[Message from the lead agent]\n" + message)
                    .handle((result, error) -> error == null
                            ? TeamTools.success("Delivered to " + id + ".")
                            : TeamTools.failure("Could not deliver to " + id + " yet (" + safe(error)
                                    + "). The worker may still be starting; try again shortly."));
        }

        private Map<String, Object> cancelTask(Map<String, Object> args) {
            String id = JsonValues.string(args.get("taskId"));
            String reason = JsonValues.string(args.get("reason"));
            CodexTurnCoordinator.Run target = null;
            synchronized (lock) {
                Task task = id == null ? null : tasks.get(id);
                if (task == null) return TeamTools.failure("Unknown task " + id);
                if (task.status == TaskStatus.QUEUED || task.status == TaskStatus.HELD) {
                    task.status = TaskStatus.CANCELLED;
                    task.detail = reason == null || reason.isBlank() ? "cancelled by the lead" : reason;
                    task.reported = true;
                } else if (task.status == TaskStatus.RUNNING) {
                    task.cancelRequested = true;
                    target = task.run;
                } else {
                    return TeamTools.failure(id + " is already " + task.status);
                }
            }
            event("cancelled", id);
            if (target != null) coordinator.stop(target);
            pump();
            return TeamTools.success("Cancellation of " + id + " requested. Dependent tasks are held.");
        }

        private Map<String, Object> retryTask(Map<String, Object> args) {
            String id = JsonValues.string(args.get("taskId"));
            String instructions = JsonValues.string(args.get("instructions"));
            synchronized (lock) {
                if (ended) return TeamTools.failure("The team has ended.");
                if (advisorFailed) {
                    return TeamTools.failure("The advisor is unavailable; call request_advice to reconnect first.");
                }
                Task task = id == null ? null : tasks.get(id);
                if (task == null) return TeamTools.failure("Unknown task " + id);
                if (task.active() || task.slotHeld || task.status == TaskStatus.COMPLETED) {
                    return TeamTools.failure(id + " is " + task.status + "; only failed, cancelled, conflicted "
                            + "or held tasks can be retried.");
                }
                if (instructions != null && !instructions.isBlank()) task.instructions = instructions.strip();
                requeue(task);
                for (Task dependent : tasks.values()) {
                    if (dependent.status == TaskStatus.HELD && dependent.dependsOn.contains(id)) requeue(dependent);
                }
            }
            event("retry", id);
            pump();
            return TeamTools.success(id + " was queued again.");
        }

        private void requeue(Task task) {
            task.status = TaskStatus.QUEUED;
            task.detail = "queued (retry)";
            task.result = "";
            task.cancelRequested = false;
            task.conflict = null;
            task.reported = true;
            task.run = null;
            task.changedPaths.clear();
        }

        private CompletableFuture<Object> requestAdvice(Map<String, Object> args) {
            String kind = JsonValues.string(args.get("kind"));
            if (kind == null || !List.of("plan", "progress", "final").contains(kind)) kind = "progress";
            String note = JsonValues.string(args.get("note"));
            CompletableFuture<String> advice = new CompletableFuture<>();
            boolean reconnect;
            synchronized (lock) {
                if (ended) return CompletableFuture.completedFuture(TeamTools.failure("The team has ended."));
                reconnect = advisorFailed;
                if (advisorFailed) {
                    advisorFailed = false;
                    advisorThreadId = null; // Reconnect on a fresh advisor thread.
                }
                if ("plan".equals(kind)) planReviewed = true;
                adviceWaiters.add(advice);
            }
            if (reconnect) event("advisorReconnect");
            String noteText = (note == null ? "" : note) + "\n\nTask snapshot:\n" + snapshot();
            requestReview(kind, noteText);
            return advice.completeOnTimeout(null, ADVICE_WAIT_MILLIS, TimeUnit.MILLISECONDS)
                    .thenApply(text -> {
                        synchronized (lock) {
                            adviceWaiters.remove(advice);
                        }
                        return (Object) (text == null
                                ? TeamTools.success("The advisor has not answered yet; its advice will be "
                                        + "delivered by await_tasks/get_tasks. Continue meanwhile.")
                                : text.startsWith("ADVISOR FAILED:") ? TeamTools.failure(text)
                                : TeamTools.success("Advisor advice:\n" + text));
                    });
        }

        // ------------------------------------------------------------ advisor

        void requestReview(String kind, String note) {
            synchronized (lock) {
                if (ended || closed) return;
                pendingReviewKinds.add(kind);
                if (note != null && !note.isBlank()) {
                    if (pendingNotes.length() > 0) pendingNotes.append("\n\n");
                    pendingNotes.append("[").append(kind).append("] ").append(TeamPrompts.bounded(note, 8_000));
                    if (pendingNotes.length() > 24_000) {
                        pendingNotes.delete(0, pendingNotes.length() - 24_000);
                    }
                }
                if (advisorRun != null || advisorFailed) return; // Coalesced into the next review.
            }
            launchReview();
        }

        private void periodicReview() {
            synchronized (lock) {
                if (ended || advisorRun != null || advisorFailed) return;
                boolean running = tasks.values().stream().anyMatch(task -> task.status == TaskStatus.RUNNING);
                if (!running || progressSignature().equals(lastReviewedSignature)) return;
            }
            requestReview("progress (periodic)", null);
        }

        private void launchReview() {
            List<String> kinds;
            String notes;
            String state;
            String threadId;
            List<CompletableFuture<String>> inFlight;
            synchronized (lock) {
                if (ended || closed || advisorRun != null || advisorFailed || pendingReviewKinds.isEmpty()) return;
                kinds = List.copyOf(pendingReviewKinds);
                notes = pendingNotes.toString();
                pendingReviewKinds.clear();
                pendingNotes.setLength(0);
                inFlight = List.copyOf(adviceWaiters);
                adviceWaiters.clear();
                state = snapshotLocked();
                lastReviewedSignature = progressSignature();
                threadId = advisorThreadId;
            }
            ProjectScope scope = readOnlyScope(lead.submission().scope());
            String message = TeamPrompts.advisorInstruction(lead.submission().rawInstruction(), kinds, notes, state,
                    threadId == null);
            CodexTurnCoordinator.Submission submission = new CodexTurnCoordinator.Submission(
                    threadId, "[Advisor] " + String.join(", ", kinds), message, scope.augment(message),
                    lead.submission().cwd(), scope, advisorSettings.model(), advisorSettings.effort(),
                    "default", MultipleAgentSettings.resolveServiceTier(settings.advisorFast(), lead.submission().serviceTier()),
                    lead.submission().configurationSignature() + "|team-advisor",
                    WorkspaceReadTools.definitions(), List.of(), false);
            CodexTurnCoordinator.Run run;
            String leadTurnId = lead.turnId();
            try {
                run = coordinator.submitChild(lead, submission, CodexTurnCoordinator.Role.ADVISOR);
            } catch (RuntimeException error) {
                advisorFinished(null, inFlight, "advisor could not start: " + safe(error));
                return;
            }
            synchronized (lock) {
                advisorRun = run;
            }
            trackChild(run);
            run.completionFuture().whenComplete((ignored, error) -> {
                recordChildTurn(lead, run, leadTurnId, true, "Advisor");
                advisorFinished(run, inFlight, null);
            });
            coordinator.start(run);
            if (ended) coordinator.stop(run);
        }

        private void advisorFinished(CodexTurnCoordinator.Run run, List<CompletableFuture<String>> inFlight,
                String startFailure) {
            String advice = null;
            String failure = startFailure;
            boolean teamEnded;
            synchronized (lock) {
                if (run != null && advisorRun == run) advisorRun = null;
                if (run != null && run.threadId() != null) advisorThreadId = run.threadId();
                teamEnded = ended;
                if (failure == null && run != null) {
                    if (run.state() == CodexTurnCoordinator.State.COMPLETED
                            && run.lastAgentMessage() != null && !run.lastAgentMessage().isBlank()) {
                        advice = run.lastAgentMessage().strip();
                    } else {
                        failure = run.diagnostic() == null ? "advisor ended without advice" : run.diagnostic();
                    }
                }
                if (failure != null && !teamEnded) advisorFailed = true;
            }
            if (teamEnded) {
                inFlight.forEach(waiter -> waiter.complete(null));
                return;
            }
            if (failure != null) {
                String text = "ADVISOR FAILED: " + failure + ". New delegation and retries are on hold; call "
                        + "request_advice to reconnect the advisor.";
                inFlight.forEach(waiter -> waiter.complete(text));
                synchronized (lock) {
                    undeliveredAdvice.add("A" + nextAdvice++ + " (advisor failure): " + text);
                }
                event("advisorFailed", failure);
                signalWaiters();
                return;
            }
            String label;
            synchronized (lock) {
                label = "A" + nextAdvice++;
            }
            boolean delivered = false;
            for (CompletableFuture<String> waiter : inFlight) {
                delivered |= waiter.complete(label + ": " + advice);
            }
            event("advice", label, TeamPrompts.bounded(advice, 2_000));
            if (!delivered) deliverAdvice(label + ": " + advice);
            launchReview(); // Reviews requested while this one ran.
        }

        /** Await/get results first; steer the running lead only when nobody is waiting. */
        private void deliverAdvice(String advice) {
            boolean waiting;
            synchronized (lock) {
                undeliveredAdvice.add(advice);
                waiting = !waiters.isEmpty();
            }
            if (waiting) {
                signalWaiters();
                return;
            }
            coordinator.steer(lead, "[Advisor advice]\n" + advice).whenComplete((result, error) -> {
                if (error == null) {
                    synchronized (lock) {
                        undeliveredAdvice.remove(advice);
                    }
                }
            });
        }

        // ---------------------------------------------------------- lifecycle

        void stopAll(String reason) {
            List<CodexTurnCoordinator.Run> toStop = end(reason);
            for (CodexTurnCoordinator.Run run : toStop) coordinator.stop(run);
            List<CodexTurnCoordinator.Run> archive;
            synchronized (lock) {
                archive = childrenToArchive;
                childrenToArchive = null;
            }
            if (archive != null) archiveChildThreads(archive);
            pump(); // Other teams may now use the freed slots.
        }

        /** Registers a worker attempt or advisor run. A child admitted after the end is archived on its own. */
        private void trackChild(CodexTurnCoordinator.Run run) {
            boolean late;
            synchronized (lock) {
                children.add(run);
                late = ended;
            }
            if (late) archiveChildThreads(List.of(run));
        }

        /** Running threads cannot be archived: wait until every stopped child has really finished. */
        private void archiveChildThreads(List<CodexTurnCoordinator.Run> runs) {
            if (runs.isEmpty()) return;
            CompletableFuture<?>[] completions = runs.stream()
                    .map(CodexTurnCoordinator.Run::completionFuture).toArray(CompletableFuture<?>[]::new);
            CompletableFuture.allOf(completions).whenComplete((ignored, error) -> {
                LinkedHashSet<String> ids = new LinkedHashSet<>();
                for (CodexTurnCoordinator.Run run : runs) {
                    if (run.threadId() != null && !run.threadId().isBlank()) ids.add(run.threadId());
                }
                if (ids.isEmpty()) return;
                try {
                    childThreads.teamEnded(lead, List.copyOf(ids));
                } catch (RuntimeException failure) {
                    CodexPlugin.logError("MULTIPLE child thread archive failed", failure);
                }
            });
        }

        void leadFinished(Throwable failure) {
            stopAll(failure == null ? "The lead agent finished" : "The lead agent ended: " + safe(failure));
        }

        private List<CodexTurnCoordinator.Run> end(String reason) {
            ArrayList<CodexTurnCoordinator.Run> toStop = new ArrayList<>();
            int unfinished = 0;
            List<CompletableFuture<Void>> pendingWaiters;
            List<CompletableFuture<String>> pendingAdvice;
            synchronized (lock) {
                if (ended) return List.of();
                ended = true;
                childrenToArchive = List.copyOf(children);
                for (Task task : tasks.values()) {
                    if (task.status == TaskStatus.QUEUED || task.status == TaskStatus.HELD) {
                        task.status = TaskStatus.CANCELLED;
                        task.detail = reason;
                        unfinished++;
                    } else if (task.status == TaskStatus.RUNNING) {
                        unfinished++;
                        if (task.run != null) toStop.add(task.run);
                    }
                }
                if (advisorRun != null) toStop.add(advisorRun);
                pendingWaiters = List.copyOf(waiters);
                waiters.clear();
                pendingAdvice = List.copyOf(adviceWaiters);
                adviceWaiters.clear();
                teams.remove(this);
            }
            pendingWaiters.forEach(waiter -> waiter.complete(null));
            pendingAdvice.forEach(waiter -> waiter.complete(null));
            if (unfinished > 0) {
                event("incomplete", unfinished, reason);
            }
            return toStop;
        }

        void signalWaiters() {
            List<CompletableFuture<Void>> snapshot;
            synchronized (lock) {
                snapshot = List.copyOf(waiters);
                waiters.clear();
            }
            snapshot.forEach(waiter -> waiter.complete(null));
            publishStatus();
        }

        /** Replayable transcript event on the lead. The View localizes by code. */
        void event(String code, Object... args) {
            ArrayList<Object> values = new ArrayList<>();
            for (Object arg : args) values.add(arg == null ? "" : String.valueOf(arg));
            coordinator.publishLocalEvent(lead, TEAM_EVENT, Map.of("title", "Team", "code", code,
                    "args", List.copyOf(values), "message", englishEvent(code, args)));
        }

        void publishStatus() {
            String status;
            synchronized (lock) {
                if (ended) return;
                status = statusLineLocked();
            }
            coordinator.publishStatus(lead, status);
        }

        // ------------------------------------------------------------ reports

        String statusLine() {
            synchronized (lock) {
                return statusLineLocked();
            }
        }

        private String statusLineLocked() {
            int running = 0;
            int queued = 0;
            int done = 0;
            int problems = 0;
            for (Task task : tasks.values()) {
                switch (task.status) {
                case RUNNING -> running++;
                case QUEUED -> queued++;
                case COMPLETED -> done++;
                default -> problems++;
                }
            }
            return "Team: " + running + " running, " + queued + " queued, " + done + " done"
                    + (problems > 0 ? ", " + problems + " failed/cancelled/held" : "")
                    + " | workers " + runningWorkers + "/" + settings.maxWorkers()
                    + (advisorRun != null ? " | advisor reviewing" : "");
        }

        private String progressSignature() {
            StringBuilder signature = new StringBuilder();
            for (Task task : tasks.values()) {
                signature.append(task.id).append(':').append(task.status).append(':').append(task.activity)
                        .append(':').append(task.changedPaths.size()).append(';');
            }
            return signature.toString();
        }

        private boolean hasActive(java.util.Set<String> targets) {
            for (Task task : tasks.values()) {
                if ((targets.isEmpty() || targets.contains(task.id)) && task.active()) return true;
            }
            return false;
        }

        private boolean hasReportable(java.util.Set<String> targets) {
            if (!undeliveredAdvice.isEmpty()) return true;
            for (Task task : tasks.values()) {
                if (!task.reported && (targets.isEmpty() || targets.contains(task.id))) return true;
            }
            return false;
        }

        String report(java.util.Set<String> targets) {
            synchronized (lock) {
                return reportLocked(targets == null ? java.util.Set.of() : targets);
            }
        }

        /** Marks finished results and advice as delivered. */
        private String reportLocked(java.util.Set<String> targets) {
            StringBuilder text = new StringBuilder();
            text.append(statusLineLocked()).append("\n\nTasks:\n").append(snapshotLocked());
            boolean header = false;
            for (Task task : tasks.values()) {
                if (task.reported) continue;
                if (!header) {
                    text.append("\nNewly finished:\n");
                    header = true;
                }
                text.append("\n### ").append(task.id).append(' ').append(task.status).append(" - ").append(task.title)
                        .append('\n');
                if (!task.detail.isBlank()) text.append("Detail: ").append(task.detail).append('\n');
                if (!task.changedPaths.isEmpty()) {
                    text.append("Files changed: ").append(String.join(", ", task.changedPaths)).append('\n');
                }
                text.append(task.result.isBlank() ? "(no final answer)" : TeamPrompts.bounded(task.result,
                        TeamPrompts.MAX_RESULT_CHARS)).append('\n');
                task.reported = true;
            }
            if (!undeliveredAdvice.isEmpty()) {
                text.append("\nAdvisor advice:\n");
                for (String advice : undeliveredAdvice) text.append(advice).append("\n\n");
                undeliveredAdvice.clear();
            }
            long active = tasks.values().stream().filter(Task::active).count();
            if (ended) {
                text.append("\nThe team has ended.");
            } else if (active > 0) {
                text.append("\n").append(active).append(" task(s) are still queued or running. Call await_tasks "
                        + "again; do not finish your turn until every task is done.");
            } else if (tasks.values().stream().anyMatch(task -> task.status == TaskStatus.CONFLICT
                    || task.status == TaskStatus.HELD || task.status == TaskStatus.FAILED)) {
                text.append("\nSome tasks failed, conflicted or are held. Resolve them (retry_task, do the work "
                        + "yourself, or explain why not) before the final review.");
            } else if (!tasks.isEmpty()) {
                text.append("\nAll tasks are finished. Integrate and verify, then call request_advice(kind=final).");
            }
            return text.toString();
        }

        String snapshot() {
            synchronized (lock) {
                return snapshotLocked();
            }
        }

        private String snapshotLocked() {
            if (tasks.isEmpty()) return "(no tasks yet)\n";
            StringBuilder text = new StringBuilder();
            for (Task task : tasks.values()) {
                text.append("- ").append(task.id).append(" [").append(task.status).append("] ").append(task.title);
                if (task.readOnly) text.append(" (read-only)");
                else if (!task.declaredPaths.isEmpty()) text.append(" paths=").append(task.declaredPaths);
                else text.append(" (unscoped)");
                if (!task.dependsOn.isEmpty()) text.append(" after=").append(task.dependsOn);
                if (task.run != null && task.status == TaskStatus.RUNNING && task.run.needsUserInput()) {
                    text.append(" - waiting for the user's approval");
                } else if (!task.detail.isBlank() && task.status != TaskStatus.COMPLETED) {
                    text.append(" - ").append(oneLine(task.detail, 200));
                }
                text.append('\n');
            }
            return text.toString();
        }

        private CodexTurnCoordinator.Submission workerSubmission(Task task) {
            CodexTurnCoordinator.Submission leadInput = lead.submission();
            String others;
            synchronized (lock) {
                StringBuilder text = new StringBuilder();
                for (Team team : teams) {
                    for (Task other : team.tasks.values()) {
                        if (other == task || !(other.status == TaskStatus.RUNNING || other.status == TaskStatus.QUEUED)
                                || other.readOnly) continue;
                        text.append("- ").append(other.id).append(' ').append(other.title).append(": ")
                                .append(other.declaredPaths.isEmpty() ? "(unscoped)" : other.declaredPaths)
                                .append('\n');
                    }
                }
                others = text.toString();
            }
            String message = TeamPrompts.workerInstruction(leadInput.rawInstruction(), task.id, task.title,
                    task.instructions, task.context, task.declaredPaths, task.readOnly, task.acceptance, others);
            ArrayList<Map<String, Object>> tools = new ArrayList<>();
            if (task.readOnly) {
                tools.addAll(WorkspaceReadTools.definitions());
            } else {
                for (Map<String, Object> definition : leadInput.dynamicTools()) {
                    if (!TeamTools.isTeamNamespace(definition)) tools.add(definition);
                }
            }
            ProjectScope scope = task.readOnly ? readOnlyScope(leadInput.scope()) : leadInput.scope();
            return new CodexTurnCoordinator.Submission(null, "[" + task.id + "] " + task.title,
                    task.instructions, scope.augment(message), leadInput.cwd(), scope, workerSettings.model(),
                    workerSettings.effort(), "default",
                    MultipleAgentSettings.resolveServiceTier(settings.workerFast(), leadInput.serviceTier()),
                    leadInput.configurationSignature() + "|team-worker", tools, List.of(), false);
        }
    }

    private static String oneLine(String value, int max) {
        String text = value == null ? "" : value.strip().replaceAll("\\s+", " ");
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    private static final Map<String, String> ENGLISH_EVENTS = Map.ofEntries(
            Map.entry("queued", "Queued {0}: {1}"),
            Map.entry("started", "Started {0}: {1} ({2})"),
            Map.entry("finished", "{0} finished: {1} {2}"),
            Map.entry("held", "{0} is held because dependency {1}"),
            Map.entry("conflict", "{0} was stopped: {1}"),
            Map.entry("cancelled", "Cancellation requested for {0}"),
            Map.entry("retry", "{0} was queued again"),
            Map.entry("advice", "Advisor {0}:\n{1}"),
            Map.entry("advisorFailed", "The advisor failed ({0}). New delegation is on hold until the lead reconnects it."),
            Map.entry("advisorReconnect", "Reconnecting the advisor"),
            Map.entry("incomplete", "The team ended with {0} unfinished task(s) and is NOT complete: {1}"));

    static String englishEvent(String code, Object... args) {
        String pattern = ENGLISH_EVENTS.getOrDefault(code, code);
        return new java.text.MessageFormat(pattern.replace("'", "''"), Locale.ROOT).format(args);
    }
}
