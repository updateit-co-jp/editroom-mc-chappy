package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;
import jp.updateit.editroom.mcchappy.ui.CodexTurnCoordinator.Run;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.Archive;

/** Records only plugin-observed turns, including while a View is detached. */
final class CodexActivityHistory implements CodexTurnCoordinator.Observer {
    private final CodexUiService service;
    private final TurnActivityStore store;
    private final Map<Run, Capture> active = new ConcurrentHashMap<>();
    private final Map<Run, CompletableFuture<Map<String, Archive>>> previous =
            Collections.synchronizedMap(new WeakHashMap<>());
    private volatile boolean enabled = true;
    private volatile long generation;
    private volatile CompletableFuture<Void> clearing = CompletableFuture.completedFuture(null);

    private static final class Capture {
        final TurnActivityTracker tracker = new TurnActivityTracker();
        final CodexView.ActivityItems items = new CodexView.ActivityItems(tracker);
        final long generation;
        String turnId;
        volatile Archive visible;
        Capture(long generation) { this.generation = generation; }
    }

    CodexActivityHistory(Path directory, CodexUiService service, boolean enabled) {
        this.store = new TurnActivityStore(directory);
        this.service = service;
        setEnabled(enabled);
    }

    synchronized void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        if (!value) {
            generation++;
            active.clear();
            previous.clear();
            // Never race a previous OFF→ON transition, nor revive an old
            // supplement if deletion failed. Another OFF will retry the purge.
            clearing = clearing.handleAsync((unused, previousFailure) -> {
                try { store.clear(); }
                catch (IOException failure) {
                    CodexPlugin.logInfo("Unable to clear local activity history");
                    throw new java.util.concurrent.CompletionException(failure);
                }
                return null;
            });
        }
    }

    boolean available() {
        CompletableFuture<Void> purge = clearing;
        return enabled && purge.isDone() && !purge.isCompletedExceptionally();
    }

    CompletableFuture<Void> pendingClear() { return clearing; }

    @Override
    public void onRunReady(Run run, ThreadSession session) {
        if (enabled && key(session.thread(), "turn") != null) active.put(run, new Capture(generation));
    }

    /** Lazy hand-off. Neither an SWT selection nor the coordinator's
     * lifecycle lock should block on history I/O. Consume the prepared rows
     * rather than holding a second transcript for each recent run. */
    Map<String, Archive> previous(Run run, Runnable ready) {
        ThreadSnapshot thread = run.initialThread();
        if (thread == null || thread.turns().isEmpty()) return Map.of();
        var prepared = previous.computeIfAbsent(run, ignored ->
                CompletableFuture.supplyAsync(() -> restore(thread))
                        .exceptionally(failure -> Map.of()));
        if (!prepared.isDone()) {
            prepared.thenRun(ready);
            return null;
        }
        previous.remove(run, prepared);
        return prepared.getNow(Map.of());
    }

    @Override
    public void onRunNotification(Run run, String method, Map<String, Object> params) {
        Capture capture = active.get(run);
        if (capture == null) return;
        String thread = JsonValues.string(params.get("threadId"));
        String turn = JsonValues.string(params.get("turnId"));
        if ((thread != null && !thread.equals(run.threadId()))
                || (turn != null && !turn.equals(run.turnId()))) return;
        // item/started may precede turn/started (which is optional).
        // Only an actual retry with a different ID resets the tracker.
        String current = run.turnId();
        if (current != null && capture.turnId != null && !capture.turnId.equals(current)) {
            Capture retry = new Capture(capture.generation);
            if (!active.replace(run, capture, retry)) return;
            capture = retry;
        }
        if (current != null) capture.turnId = current;
        if ("item/started".equals(method) || "item/completed".equals(method)) {
            capture.items.item(JsonValues.object(params.get("item")), "item/completed".equals(method));
        } else if ("turn/diff/updated".equals(method)) {
            capture.tracker.event(UiMessages.text("activity.diff"), "Codex updated this turn's diff");
        }
    }

    void completed(Run run, String turnId, Archive visible) {
        Capture capture = active.get(run);
        if (capture != null && turnId != null && turnId.equals(run.turnId())) capture.visible = visible;
    }

    @Override
    public CompletableFuture<Void> prepareRunFinished(Run run, Throwable failure) {
        Capture capture = active.remove(run);
        if (capture == null || !enabled) return CompletableFuture.completedFuture(null);
        String turnId = run.turnId();
        if (capture.turnId != null && !capture.turnId.equals(turnId)) return CompletableFuture.completedFuture(null);
        String key = key(run.initialThread(), turnId);
        if (key == null) return CompletableFuture.completedFuture(null);
        Archive observed = capture.visible == null ? capture.tracker.archive(false) : capture.visible;
        if (observed.snapshot().sections().isEmpty()) return CompletableFuture.completedFuture(null);
        // Compare only the final, matching turn after the execution process
        // closed. Never reconnect or resume for a supplementary history write.
        return service.latestActivityTurn(run.threadId()).completeOnTimeout(Map.of(), 2, TimeUnit.SECONDS)
                .handleAsync((turn, error) -> {
                    boolean found = error == null && turn != null && turnId.equals(turn.get("id"))
                            && "full".equals(turn.get("itemsView")) && turn.get("items") instanceof java.util.List<?>;
                    Archive reference = found ? project(turn) : null;
                    synchronized (store) {
                        if (available() && capture.generation == generation) {
                            try { store.write(key, found ? identity(turn) : "", observed, reference); }
                            catch (IOException | RuntimeException ignored) {
                                CodexPlugin.logInfo("Unable to save supplemental activity; using Codex history");
                            }
                        }
                    }
                    return null;
                });
    }

    Map<String, Archive> restore(ThreadSnapshot snapshot) {
        if (snapshot == null || snapshot.turns().isEmpty()) return Map.of();
        Map<String, Archive> restored = new HashMap<>();
        for (var turn : snapshot.turns()) {
            String id = JsonValues.string(turn.get("id"));
            if (id == null || id.isBlank()) continue;
            Archive rows = restoreTurn(snapshot, turn);
            if (!rows.snapshot().sections().isEmpty()) restored.put(id, rows);
        }
        return Map.copyOf(restored);
    }

    /** Called from a history worker, including for turns outside the recent window. */
    Archive restoreTurn(ThreadSnapshot metadata, Map<String, Object> turn) {
        Archive rows = project(turn);
        String key = key(metadata, JsonValues.string(turn.get("id")));
        long current = generation;
        if (available() && key != null && !"summary".equals(turn.get("itemsView"))) {
            Archive restored = store.read(key, identity(turn), rows);
            if (enabled && current == generation) return restored;
        }
        return rows;
    }

    static Archive project(Map<String, Object> turn) {
        TurnActivityTracker tracker = new TurnActivityTracker();
        CodexView.ActivityItems projection = new CodexView.ActivityItems(tracker);
        int number = 0;
        for (Object raw : JsonValues.array(turn.get("items"))) {
            Map<String, Object> item = JsonValues.object(raw);
            if (!(item.get("id") instanceof String id) || id.isBlank()) {
                item = new HashMap<>(item);
                item.put("id", "legacy:" + number);
            }
            projection.item(item, true);
            number++;
        }
        return tracker.archive();
    }

    // Do not read the rollout or trust it as a filesystem location. It only
    // provides a namespace that changes with CODEX_HOME. An explicitly
    // persistent server thread, not a cached ID alone, is required.
    static String key(ThreadSnapshot thread, String turnId) {
        if (thread == null || thread.id() == null || thread.id().isBlank() || turnId == null || turnId.isBlank()
                || !Boolean.FALSE.equals(thread.raw().get("ephemeral"))) return null;
        String path = JsonValues.string(thread.raw().get("path"));
        if (path == null || path.isBlank()) return null;
        // Archive moves a rollout between sessions/YYYY/MM/DD and archived_sessions.
        // Canonicalise only those known shapes; keep unrelated homes separate.
        String normalized = path.replace((char) 92, '/').replaceFirst(
                "/(?:sessions/[0-9]{4}/[0-9]{2}/[0-9]{2}|archived_sessions)/(?=rollout-[^/]+[.]jsonl$)", "/");
        return TurnActivityStore.digest(normalized) + ":" + thread.raw().get("createdAt") + ":"
                + TurnActivityStore.digest(thread.id()) + ":" + TurnActivityStore.digest(turnId);
    }

    // A rewritten/rolled-back CLI turn is not the same display, even if its
    // external ID was reused. Keep only a fingerprint, never the source items.
    static String identity(Map<String, Object> turn) {
        StringBuilder ids = new StringBuilder();
        for (Object raw : JsonValues.array(turn.get("items"))) {
            var item = JsonValues.object(raw);
            String id = JsonValues.string(item.get("id"));
            ids.append(item.get("type")).append(':').append(id == null ? -1 : id.length())
                    .append(':').append(id).append(';');
            // Detect a rewritten prompt/operation even if an older server
            // assigns IDs by position. Never store these fields themselves.
            if ("userMessage".equals(item.get("type"))) {
                for (Object part : JsonValues.array(item.get("content"))) {
                    String text = JsonValues.string(JsonValues.object(part).get("text"));
                    if (text != null) ids.append(TurnActivityStore.digest(text));
                }
            }
            if (item.get("command") instanceof String command) ids.append(TurnActivityStore.digest(command));
        }
        return TurnActivityStore.digest(ids.toString());
    }

    @Override public void onRunFinished(Run run, Throwable failure) { active.remove(run); }
    @Override public void onRunStatus(Run run, String status) { }
    @Override public CompletableFuture<Object> onRunServerRequest(Run run, ServerRequest request) { return null; }
}
