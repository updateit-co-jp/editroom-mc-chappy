package jp.updateit.editroom.mcchappy.ui;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.eclipse.jface.preference.IPreferenceStore;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;

/**
 * Collects original worker notifications for the lifetime of the plug-in.
 * Views only display this shared index; closing a View must not discard the
 * results of a running turn or depend on the bounded transcript replay.
 */
final class CodexFileChangeTracker implements CodexTurnCoordinator.Observer {
    private final FileChangeSupport changes;
    private final Map<CodexTurnCoordinator.Run, Set<String>> observedTurns = new ConcurrentHashMap<>();
    private final Function<Path, Charset> charsetResolver;
    private final Function<List<Path>, Set<Path>> derivedResolver;
    private final Map<CodexTurnCoordinator.Run, Capture> captures = new ConcurrentHashMap<>();
    private final Object captureLock = new Object();

    private static final class Capture {
        final List<Path> roots;
        final CompletableFuture<WorkspaceChangeCapture.Snapshot> baseline = new CompletableFuture<>();
        volatile boolean overlaps;
        jp.updateit.editroom.mcchappy.core.ChangeHistoryExclusions patterns;
        Set<Path> derived;
        Capture(List<Path> roots) { this.roots = roots; }
    }

    CodexFileChangeTracker(FileChangeSupport changes) {
        this(changes, FileChangeSupport::workspaceCharset);
    }

    CodexFileChangeTracker(FileChangeSupport changes, Function<Path, Charset> charsetResolver) {
        this(changes, charsetResolver, ignored -> Set.of());
    }

    CodexFileChangeTracker(FileChangeSupport changes, Function<Path, Charset> charsetResolver,
            Function<List<Path>, Set<Path>> derivedResolver) {
        this.changes = java.util.Objects.requireNonNull(changes);
        this.charsetResolver = java.util.Objects.requireNonNull(charsetResolver);
        this.derivedResolver = java.util.Objects.requireNonNull(derivedResolver);
    }

    /** Spool budget and policy from the Codex preferences, read once per request. */
    private static WorkspaceChangeCapture.Limits snapshotLimits() {
        IPreferenceStore store = CodexPlugin.requireDefault().getPreferenceStore();
        return WorkspaceChangeCapture.limits(store.getInt(PreferenceConstants.SNAPSHOT_LIMIT_MIB),
                WorkspaceChangeCapture.StorageMode.parse(store.getString(PreferenceConstants.SNAPSHOT_STORAGE_MODE)),
                store.getString(PreferenceConstants.TEXT_FILE_EXTENSIONS));
    }

    /** Plan mode is read-only and compaction edits no files; neither scans the projects. */
    private static boolean capturesWorkspace(CodexTurnCoordinator.Run run) {
        String mode = run.submission().mode();
        return !"plan".equals(mode) && !"compact".equals(mode);
    }

    @Override
    public CompletableFuture<Void> prepareTurn(CodexTurnCoordinator.Run run) {
        if (!capturesWorkspace(run)) return CompletableFuture.completedFuture(null);
        Capture capture = new Capture(run.submission().scope().projects().stream()
                .map(project -> project.path()).toList());
        capture.patterns = new jp.updateit.editroom.mcchappy.core.ChangeHistoryExclusions(CodexPlugin.requireDefault().getPreferenceStore()
                .getString(PreferenceConstants.CHANGE_HISTORY_EXCLUSIONS));
        capture.derived = derivedDirectories(capture.roots);
        java.util.ArrayList<String> expressions = new java.util.ArrayList<>(capture.patterns.absolutePatterns(capture.roots));
        expressions.addAll(new jp.updateit.editroom.mcchappy.core.ChangeHistoryExclusions("**/.git/\n**/.svn/\n**/.hg/\n**/.metadata/").absolutePatterns(capture.roots));
        for (Path folder : capture.derived) expressions.add("^" + java.util.regex.Pattern.quote(folder.toAbsolutePath().normalize().toString().replace('\\', '/')) + "(?:/.*)?$");
        changes.configureExclusions(run.threadId(), run.turnId(), expressions);
        synchronized (captureLock) {
            for (Capture other : captures.values()) {
                if (capture.roots.stream().anyMatch(root -> other.roots.stream()
                        .anyMatch(path -> path.startsWith(root) || root.startsWith(path)))) {
                    capture.overlaps = true;
                    other.overlaps = true;
                }
            }
            captures.put(run, capture);
        }
        changes.collectionStarted(run.threadId());
        WorkspaceChangeCapture.Limits limits = snapshotLimits();
        try {
            CompletableFuture.supplyAsync(() -> WorkspaceChangeCapture.capture(capture.roots, charsetResolver,
                    limits, capture.derived, path -> capture.patterns.excludes(path, capture.roots)))
                    .whenComplete((snapshot, error) -> {
                        // Complete ownership even when an unchecked failure
                        // escapes capture; no pending baseline may strand Stop.
                        if (error != null) capture.baseline.completeExceptionally(error);
                        else capture.baseline.complete(snapshot);
                    });
        } catch (RuntimeException schedulingError) {
            capture.baseline.completeExceptionally(schedulingError);
        }
        // The coordinator awaits this future before sending turn/start. Even
        // an immediately executing command cannot outrun the before-image.
        return capture.baseline.handle((snapshot, error) -> null);
    }

    @Override
    public CompletableFuture<Void> prepareRunFinished(CodexTurnCoordinator.Run run, Throwable failure) {
        Capture capture = captures.get(run);
        if (capture == null) return CompletableFuture.completedFuture(null);
        return capture.baseline.handleAsync((snapshot, error) -> {
            try {
                if (!run.hasStartedTurn()) {
                    changes.collectionFailed(run.threadId(), run.turnId(), run.submission().cwd(),
                            "The request did not start; no request comparison was recorded.");
                } else if (error != null) {
                    changes.collectionFailed(run.threadId(), run.turnId(), run.submission().cwd(),
                            "Unable to capture the project files before this request: " + safeMessage(error));
                } else {
                    java.util.Set<Path> reported = new java.util.LinkedHashSet<>();
                    for (jp.updateit.editroom.mcchappy.core.FileChangeRecord.File file :
                            changes.filesForTurn(run.threadId(), run.turnId()).files()) {
                        try { reported.add(Path.of(file.path())); }
                        catch (java.nio.file.InvalidPathException ignored) { }
                    }
                    String note = capture.overlaps
                            ? "These before/after contents describe changes observed during this request. "
                                    + "Another Codex request overlapped the same project scope; the author of each write cannot be distinguished."
                            : null;
                    changes.recordWorkspaceChanges(run.threadId(), run.turnId(), run.submission().cwd(),
                            snapshot, reported, note);
                }
            } catch (RuntimeException captureError) {
                changes.collectionFailed(run.threadId(), run.turnId(), run.submission().cwd(),
                        "Unable to finish checking the project files for this request: " + safeMessage(captureError));
            } finally {
                // A stopped request may finish after its baseline was captured
                // but before any turn/start RPC. It owns temporary bytes too.
                try { if (snapshot != null) snapshot.close(); }
                finally { synchronized (captureLock) { captures.remove(run, capture); } }
            }
            return null;
        });
    }

    private Set<Path> derivedDirectories(List<Path> roots) {
        // Missing derived flags only widen the scan; they must not fail capture.
        try {
            Set<Path> derived = derivedResolver.apply(roots);
            return derived == null ? Set.of() : derived;
        } catch (RuntimeException ignored) {
            return Set.of();
        }
    }

    private static String safeMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }

    @Override
    public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) {
        changes.setThreadCwd(run.threadId(), run.submission().cwd());
        if (capturesWorkspace(run)) changes.collectionStarted(run.threadId());
        if (session != null) {
            // A resumed session may contain only a window of older turns.
            // Retain its metadata without claiming a complete history read.
            changes.acceptHistoryTurns(run.threadId(), run.submission().cwd(), session.thread().turns());
        }
    }

    @Override
    public void onRunNotification(CodexTurnCoordinator.Run run, String method, Map<String, Object> params) {
        boolean item = ("item/started".equals(method) || "item/completed".equals(method))
                && "fileChange".equals(JsonValues.nestedString(params, "item", "type"));
        boolean patch = "item/fileChange/patchUpdated".equals(method);
        boolean diff = "turn/diff/updated".equals(method);
        boolean started = "turn/started".equals(method);
        boolean completed = "turn/completed".equals(method);
        if (!item && !patch && !diff && !started && !completed) return;

        String ownerThread = JsonValues.string(params.get("threadId"));
        if (ownerThread == null || ownerThread.isBlank()) ownerThread = run.threadId();
        if (ownerThread == null || ownerThread.isBlank()
                || (run.threadId() != null && !run.threadId().equals(ownerThread))) return;
        changes.setThreadCwd(ownerThread, run.submission().cwd());
        if (started || completed) {
            Map<String, Object> turn = JsonValues.object(params.get("turn"));
            String ownerTurn = JsonValues.string(turn.get("id"));
            if (ownerTurn == null || ownerTurn.isBlank()) ownerTurn = run.turnId();
            rememberTurn(run, ownerTurn);
            if (started) changes.startTurn(ownerThread, ownerTurn, run.submission().cwd());
            else {
                changes.acceptHistoryTurns(ownerThread, run.submission().cwd(), List.of(turn));
                changes.completeTurn(ownerThread, ownerTurn);
            }
            finishLateEvent(run, ownerThread, ownerTurn);
        } else {
            Map<String, Object> owned = new LinkedHashMap<>(params);
            owned.put("threadId", ownerThread);
            String ownerTurn = JsonValues.string(owned.get("turnId"));
            if ((ownerTurn == null || ownerTurn.isBlank()) && run.turnId() != null) {
                ownerTurn = run.turnId();
                owned.put("turnId", ownerTurn);
            }
            // turn/started is optional. This collector is attached before the
            // worker launches, so its first item also starts a complete live
            // sequence; an omitted start must not make saved changes unusable.
            rememberTurn(run, ownerTurn);
            changes.startTurn(ownerThread, ownerTurn, run.submission().cwd());
            changes.acceptEvent(method, owned);
            if (diff && !run.busy()) {
                // The coordinator accepted this original notification before
                // finishing. Termination may have sealed the aggregate while
                // another observer was still handling that accepted event.
                changes.acceptFinalTurnDiff(owned);
            }
            finishLateEvent(run, ownerThread, ownerTurn);
        }
    }

    @Override
    public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) {
        // Failure/interrupt/process exit need not send turn/completed.
        Set<String> known = observedTurns.remove(run);
        if (known != null) for (String turn : known) changes.completeTurn(run.threadId(), turn);
        changes.completeTurn(run.threadId(), run.turnId());
        changes.collectionSettled(run.threadId());
    }

    private void rememberTurn(CodexTurnCoordinator.Run run, String turn) {
        // An item can name the actual turn before its start RPC response is
        // received. A failed start response must not discard that known work.
        if (turn != null && !turn.isBlank()) {
            observedTurns.computeIfAbsent(run, ignored -> ConcurrentHashMap.newKeySet()).add(turn);
        }
    }

    private void finishLateEvent(CodexTurnCoordinator.Run run, String thread, String turn) {
        // A process error can race with an already-dispatched final item.
        // Preserve that item even when onRunFinished won the race.
        if (!run.busy()) {
            changes.completeTurn(thread, turn);
            observedTurns.remove(run);
        }
    }

    @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
    @Override public CompletableFuture<Object> onRunServerRequest(
            CodexTurnCoordinator.Run run, ServerRequest request) { return null; }
}
