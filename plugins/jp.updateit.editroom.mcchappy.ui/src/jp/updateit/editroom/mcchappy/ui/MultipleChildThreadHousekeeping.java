package jp.updateit.editroom.mcchappy.ui;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Keeps MULTIPLE worker/advisor threads out of the user's normal Codex history.
 *
 * <p>Every child thread is recorded in a {@link MultipleChildThreadStore} and
 * given a recognizable title ({@code [T1] ...}, {@code [Advisor] ...}). When the
 * team ends and every child run has finished, the threads are archived with
 * {@code thread/archive}. Archived threads disappear from the default
 * {@code thread/list} of every client (plug-in, Codex CLI, VS Code) and stay
 * viewable and restorable from the plug-in's Archived history. Entries left by a
 * crash or a failed archive are swept once per Eclipse session.
 */
final class MultipleChildThreadHousekeeping implements MultipleAgentCoordinator.ChildThreads {
    /** Server calls the housekeeping needs; the plug-in's main {@link CodexUiService} in production. */
    interface Server {
        CompletableFuture<Map<String, Object>> renameThread(String threadId, String name);
        CompletableFuture<Map<String, Object>> archiveThread(String threadId);
    }

    private static final int TITLE_LIMIT = 160;

    private final MultipleChildThreadStore store;
    private final MultipleTeamTranscriptStore teams;
    private final Server server;
    private final BooleanSupplier archiveEnabled;
    private final CopyOnWriteArrayList<Consumer<String>> archivedListeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean swept = new AtomicBoolean();
    /** Archived by this housekeeping in this Eclipse session; seeds a reopened View. */
    private final java.util.Set<String> archivedThisSession = java.util.concurrent.ConcurrentHashMap.newKeySet();

    MultipleChildThreadHousekeeping(MultipleChildThreadStore store, Server server, BooleanSupplier archiveEnabled) {
        this(store, new MultipleTeamTranscriptStore(null), server, archiveEnabled);
    }

    MultipleChildThreadHousekeeping(MultipleChildThreadStore store, MultipleTeamTranscriptStore teams,
            Server server, BooleanSupplier archiveEnabled) {
        this.store = java.util.Objects.requireNonNull(store, "store");
        this.teams = java.util.Objects.requireNonNull(teams, "teams");
        this.server = java.util.Objects.requireNonNull(server, "server");
        this.archiveEnabled = archiveEnabled == null ? () -> true : archiveEnabled;
    }

    @Override
    public void childTurnFinished(TeamTurnLink link) {
        teams.put(link);
    }

    /** Finished worker and advisor turns of one lead thread, oldest first; survives archiving. */
    List<TeamTurnLink> teamTurnLinks(String leadThreadId) {
        return teams.linksFor(leadThreadId);
    }

    static Server server(CodexUiService service) {
        java.util.Objects.requireNonNull(service, "service");
        return new Server() {
            @Override public CompletableFuture<Map<String, Object>> renameThread(String threadId, String name) {
                return service.renameThread(threadId, name);
            }
            @Override public CompletableFuture<Map<String, Object>> archiveThread(String threadId) {
                return service.archiveThread(threadId);
            }
        };
    }

    /** Called with a thread ID (on a background thread) after it was archived automatically. */
    void addArchivedListener(Consumer<String> listener) {
        if (listener != null) archivedListeners.addIfAbsent(listener);
    }

    void removeArchivedListener(Consumer<String> listener) {
        archivedListeners.remove(listener);
    }

    /** Threads archived automatically during this Eclipse session. */
    java.util.Set<String> archivedThreadIds() {
        return java.util.Set.copyOf(archivedThisSession);
    }

    /** The user restored a thread: a reopened View must not hide it again. */
    void forgetArchived(String threadId) {
        if (threadId != null) archivedThisSession.remove(threadId);
    }

    /** True for a MULTIPLE worker/advisor thread that has not been archived yet. */
    boolean isPendingChildThread(String threadId) {
        return store.contains(threadId);
    }

    @Override
    public void childThreadStarted(CodexTurnCoordinator.Run child, String threadId, String title) {
        if (threadId == null || threadId.isBlank()) return;
        String leadThreadId = child == null || child.parentRun() == null ? null : child.parentRun().threadId();
        store.put(threadId, leadThreadId, title);
        String name = boundedTitle(title);
        if (name.isEmpty()) return;
        try {
            server.renameThread(threadId, name).whenComplete((ignored, error) -> {
                if (error != null) {
                    CodexPlugin.logError("Unable to name MULTIPLE child thread " + threadId, unwrap(error));
                }
            });
        } catch (RuntimeException error) {
            CodexPlugin.logError("Unable to name MULTIPLE child thread " + threadId, error);
        }
    }

    @Override
    public CompletableFuture<Void> teamEnded(CodexTurnCoordinator.Run lead, List<String> childThreadIds) {
        if (childThreadIds == null || childThreadIds.isEmpty()) return CompletableFuture.completedFuture(null);
        if (!archiveEnabled.getAsBoolean()) {
            // The user keeps sub-agent threads in the normal history: stop hiding them.
            childThreadIds.forEach(store::remove);
            return CompletableFuture.completedFuture(null);
        }
        return archiveAll(childThreadIds);
    }

    /**
     * Archives ledger entries left by an earlier session (crash, failed archive),
     * once per Eclipse session. Threads whose run is still active are skipped.
     */
    CompletableFuture<Void> sweepOnce(Predicate<String> stillRunning) {
        if (!swept.compareAndSet(false, true)) return CompletableFuture.completedFuture(null);
        Predicate<String> running = stillRunning == null ? id -> false : stillRunning;
        List<String> leftovers = store.threadIds().stream().filter(id -> !running.test(id)).toList();
        if (leftovers.isEmpty()) return CompletableFuture.completedFuture(null);
        if (!archiveEnabled.getAsBoolean()) {
            leftovers.forEach(store::remove);
            return CompletableFuture.completedFuture(null);
        }
        return archiveAll(leftovers);
    }

    private CompletableFuture<Void> archiveAll(List<String> threadIds) {
        // One at a time: thread/archive moves rollout files on disk.
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (String threadId : threadIds) {
            if (threadId == null || threadId.isBlank()) continue;
            chain = chain.thenCompose(ignored -> archive(threadId));
        }
        return chain;
    }

    private CompletableFuture<Void> archive(String threadId) {
        CompletableFuture<Map<String, Object>> request;
        try {
            request = server.archiveThread(threadId);
        } catch (RuntimeException error) {
            request = CompletableFuture.failedFuture(error);
        }
        return request.handle((ignored, error) -> {
            Throwable cause = error == null ? null : unwrap(error);
            if (cause == null || alreadyGone(cause)) {
                store.remove(threadId);
                archivedThisSession.add(threadId);
                for (Consumer<String> listener : archivedListeners) {
                    try {
                        listener.accept(threadId);
                    } catch (RuntimeException listenerError) {
                        CodexPlugin.logError("MULTIPLE archive listener failed", listenerError);
                    }
                }
            } else {
                // Kept in the ledger: the next Eclipse session retries.
                CodexPlugin.logError("Unable to archive MULTIPLE child thread " + threadId, cause);
            }
            return null;
        });
    }

    /** The thread no longer exists in the active history, so there is nothing left to archive. */
    static boolean alreadyGone(Throwable error) {
        String message = error == null || error.getMessage() == null ? ""
                : error.getMessage().toLowerCase(Locale.ROOT);
        return message.contains("not found") || message.contains("no rollout")
                || message.contains("already archived");
    }

    static String boundedTitle(String title) {
        String value = title == null ? "" : title.replaceAll("\\s+", " ").strip();
        if (value.codePointCount(0, value.length()) <= TITLE_LIMIT) return value;
        return value.substring(0, value.offsetByCodePoints(0, TITLE_LIMIT - 1)).strip() + "…";
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause;
    }
}
