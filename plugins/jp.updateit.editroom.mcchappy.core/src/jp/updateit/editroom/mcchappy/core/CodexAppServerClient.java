package jp.updateit.editroom.mcchappy.core;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.AccountReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.LoginStartResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelListResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitsReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadListResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

public final class CodexAppServerClient implements Closeable {
    private static final Duration DEFAULT_CONTROL_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration DEFAULT_HISTORY_TIMEOUT = Duration.ofMinutes(3);
    private static final int RESUME_TURN_PAGE_LIMIT = 20;
    // Full items include tool results and patches. Keep each RPC as small as
    // the full history viewer and never follow cursors beyond the UI window.
    private static final int ACTIVITY_PAGE_LIMIT = 4;
    private static final List<String> DEFAULT_OPT_OUT_NOTIFICATION_METHODS = List.of(
            // Suppress display-only intermediate text. File patch updates carry
            // comparison data and must remain enabled, including when the final
            // item/completed notification is compact.
            "item/commandExecution/outputDelta",
            "item/reasoning/textDelta",
            "item/reasoning/summaryTextDelta",
            "item/fileChange/outputDelta",
            "item/mcpToolCall/progress",
            "item/plan/delta",
            "thread/tokenUsage/updated",
            "thread/status/changed");
    private final JsonRpcConnection connection;
    private final Duration controlTimeout;
    private final Duration historyTimeout;
    private CodexAppServerClient(JsonRpcConnection connection, Duration controlTimeout, Duration historyTimeout) {
        this.connection = connection;
        this.controlTimeout = requirePositive(controlTimeout, "controlTimeout");
        this.historyTimeout = requirePositive(historyTimeout, "historyTimeout");
    }

    public static CodexAppServerClient launch(List<String> command, Path workingDirectory, JsonRpcListener listener)
            throws IOException {
        return launch(command, workingDirectory, listener, DEFAULT_CONTROL_TIMEOUT, DEFAULT_HISTORY_TIMEOUT, Map.of());
    }

    public static CodexAppServerClient launch(List<String> command, Path workingDirectory, JsonRpcListener listener,
            Duration controlTimeout, Duration historyTimeout) throws IOException {
        return launch(command, workingDirectory, listener, controlTimeout, historyTimeout, Map.of());
    }

    public static CodexAppServerClient launch(List<String> command, Path workingDirectory, JsonRpcListener listener,
            Duration controlTimeout, Duration historyTimeout, Map<String, String> environment) throws IOException {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("command must not be empty");
        }
        ProcessBuilder builder = new ProcessBuilder(new ArrayList<>(command));
        if (workingDirectory != null) {
            builder.directory(workingDirectory.toFile());
        }
        if (environment != null && !environment.isEmpty()) {
            builder.environment().putAll(environment);
        }
        builder.redirectErrorStream(false);
        Process process = builder.start();
        return new CodexAppServerClient(new JsonRpcConnection(process, listener), controlTimeout, historyTimeout);
    }

    public CompletableFuture<Map<String, Object>> initialize(String clientName, String title, String version) {
        Map<String, Object> params = Map.of(
                "clientInfo", Map.of("name", clientName, "title", title, "version", version),
                "capabilities", Map.of(
                        "experimentalApi", true,
                        "optOutNotificationMethods", DEFAULT_OPT_OUT_NOTIFICATION_METHODS));
        return objectResult(connection.request("initialize", params, controlTimeout))
                .thenCompose(result -> connection.notify("initialized", Map.of())
                        .thenApply(ignored -> result));
    }

    public CompletableFuture<AccountReadResult> accountRead() {
        return objectResult(connection.request("account/read", Map.of("refreshToken", false), controlTimeout))
                .thenApply(AccountReadResult::fromMap);
    }

    public CompletableFuture<RateLimitsReadResult> accountRateLimitsRead() {
        return objectResult(connection.request("account/rateLimits/read", Map.of(), controlTimeout))
                .thenApply(RateLimitsReadResult::fromMap);
    }

    public CompletableFuture<LoginStartResult> loginChatGpt() {
        return objectResult(connection.request("account/login/start",
                Map.of("type", "chatgpt", "useHostedLoginSuccessPage", true, "appBrand", "codex"),
                controlTimeout)).thenApply(LoginStartResult::fromMap);
    }

    public CompletableFuture<LoginStartResult> loginChatGptDeviceCode() {
        return objectResult(connection.request("account/login/start",
                Map.of("type", "chatgptDeviceCode"), controlTimeout))
                .thenApply(LoginStartResult::fromMap);
    }

    public CompletableFuture<LoginStartResult> loginApiKey(String apiKey) {
        Objects.requireNonNull(apiKey, "apiKey");
        return objectResult(connection.request("account/login/start",
                Map.of("type", "apiKey", "apiKey", apiKey), controlTimeout))
                .thenApply(LoginStartResult::fromMap);
    }

    public CompletableFuture<Map<String, Object>> logout() {
        return objectResult(connection.request("account/logout", Map.of(), controlTimeout));
    }

    public CompletableFuture<ModelListResult> modelList() {
        return objectResult(connection.request("model/list", Map.of("includeHidden", false), controlTimeout))
                .thenApply(ModelListResult::fromMap);
    }

    public CompletableFuture<ThreadListResult> threadList(Path cwd, String cursor, int limit) {
        return objectResult(connection.request("thread/list", threadListParams(cwd, cursor, limit), historyTimeout))
                .thenApply(ThreadListResult::fromMap);
    }

    public CompletableFuture<ThreadHistoryPage> threadHistory(Path cwd, String cursor, int limit) {
        return threadHistory(cwd, cursor, limit, false);
    }

    /** Archived and active histories are separate server-side result sets. */
    public CompletableFuture<ThreadHistoryPage> threadHistory(
            Path cwd, String cursor, int limit, boolean archived) {
        Map<String, Object> params = threadListParams(cwd, cursor, limit);
        if (archived) {
            params.put("archived", true);
        }
        return objectResult(connection.request("thread/list", params, historyTimeout))
                .thenApply(ThreadHistoryPage::fromMap);
    }

    private static Map<String, Object> threadListParams(Path cwd, String cursor, int limit) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        if (cursor != null && !cursor.isBlank()) {
            params.put("cursor", cursor);
        }
        params.put("limit", Math.max(1, Math.min(limit, 25)));
        params.put("sortKey", "recency_at");
        params.put("sortDirection", "desc");
        // Allow App Server to scan rollout JSONL and repair stale pre-upgrade state DB rows.
        params.put("useStateDbOnly", false);
        if (cwd != null) {
            params.put("cwd", List.of(cwd.toAbsolutePath().normalize().toString()));
        }
        return params;
    }

    public CompletableFuture<ThreadSnapshot> threadRead(String threadId, boolean includeTurns) {
        Objects.requireNonNull(threadId, "threadId");
        return objectResult(connection.request("thread/read",
                Map.of("threadId", threadId, "includeTurns", includeTurns), historyTimeout))
                .thenApply(result -> ThreadSnapshot.fromMap(JsonValues.object(result.get("thread"))));
    }

    /** Read a bounded, recent transcript without resuming an active Codex thread. */
    public CompletableFuture<ThreadSnapshot> readThreadWindow(String threadId) {
        return threadRead(threadId, false).thenCompose(snapshot ->
                loadRecentTurns(threadId)
                        .handle((turns, firstError) -> {
                            if (firstError == null && turns != null && !turns.isEmpty()) {
                                return CompletableFuture.completedFuture(withTurns(snapshot, turns));
                            }
                            // A few rollout generations acknowledge thread/turns/list
                            // but return an empty page for otherwise nonempty history.
                            // An empty page is not proof that item-level history is empty.
                            return loadRecentItemsAsTurns(threadId)
                                    .handle((items, secondError) -> {
                                        if (secondError == null && items != null && !items.isEmpty()) {
                                            return CompletableFuture.completedFuture(withTurns(snapshot, items));
                                        }
                                        // Older servers do not implement paged reads. Use
                                        // thread/read as the compatibility fallback, still
                                        // never a thread/resume side effect.
                                        return threadRead(threadId, true).thenApply(full ->
                                                withTurns(full, newestTurns(full.turns())));
                                    }).thenCompose(next -> next);
                        }).thenCompose(next -> next));
    }

    /** Opt-in full history read. Never resumes, steers, or mutates the thread. */
    public CompletableFuture<ThreadDetailsPage> readThreadDetailsPage(String threadId, String cursor) {
        return readThreadDetailsPage(threadId, cursor, false);
    }

    /** itemPages is a local transport choice; the upstream cursor stays opaque. */
    public CompletableFuture<ThreadDetailsPage> readThreadDetailsPage(
            String threadId, String cursor, boolean itemPages) {
        if (threadId == null || threadId.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("threadId is required"));
        }
        if (itemPages) return readThreadDetailsItems(threadId, cursor);
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("limit", 4);
        params.put("sortDirection", "asc");
        params.put("itemsView", "full");
        if (cursor != null && !cursor.isBlank()) params.put("cursor", cursor);
        return objectResult(connection.request("thread/turns/list", params, historyTimeout))
                .thenApply(ThreadDetailsPage::fromMap).handle((page, error) -> {
                    if (error == null) {
                        // Some persisted threads have items but no turn index.
                        if (cursor == null && page.turns().isEmpty() && page.nextCursor() == null) {
                            return readThreadDetailsItems(threadId, null);
                        }
                        return CompletableFuture.completedFuture(page);
                    }
                    Throwable cause = unwrapCompletion(error);
                    // Never restart from page one after a partial/failed load.
                    if (cursor == null && unsupportedHistoryMethod(cause)) {
                        return readThreadDetailsItems(threadId, null);
                    }
                    return CompletableFuture.<ThreadDetailsPage>failedFuture(cause);
                }).thenCompose(next -> next);
    }

    private CompletableFuture<ThreadDetailsPage> readThreadDetailsItems(String threadId, String cursor) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("limit", 50);
        params.put("sortDirection", "asc");
        if (cursor != null && !cursor.isBlank()) params.put("cursor", cursor);
        return objectResult(connection.request("thread/items/list", params, historyTimeout))
                .thenApply(ThreadDetailsPage::fromItems).handle((page, error) -> {
                    if (error == null) return CompletableFuture.completedFuture(page);
                    Throwable cause = unwrapCompletion(error);
                    if (cursor == null && unsupportedHistoryMethod(cause)) {
                        return threadRead(threadId, true).thenApply(snapshot ->
                                ThreadDetailsPage.fromMap(Map.of("data", snapshot.turns())));
                    }
                    return CompletableFuture.<ThreadDetailsPage>failedFuture(cause);
                }).thenCompose(next -> next);
    }

    private static boolean unsupportedHistoryMethod(Throwable cause) {
        return cause instanceof JsonRpcException rpc
                && JsonValues.longValueOrDefault(rpc.error().get("code"), 0L) == -32601L;
    }

    public CompletableFuture<ThreadSnapshot> resumeThread(String threadId, String model) {
        return resumeThread(threadId, model, null);
    }

    public CompletableFuture<ThreadSnapshot> resumeThread(String threadId, String model, ProjectScope projectScope) {
        return resumeThreadSession(threadId, model, projectScope).thenApply(ThreadSession::thread);
    }

    /**
     * Resumes a saved thread without overriding its persisted model settings.
     * The App Server response is authoritative for the model and reasoning effort.
     */
    public CompletableFuture<ThreadSession> resumeThreadSession(String threadId, ProjectScope projectScope) {
        return resumeThreadSession(threadId, null, projectScope);
    }

    public CompletableFuture<ThreadSession> resumeThreadSession(
            String threadId, String modelOverride, ProjectScope projectScope) {
        Objects.requireNonNull(threadId, "threadId");
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        // Upstream App Server reconstructs the complete persisted transcript unless
        // excludeTurns is requested. Resume only the live session here and page a
        // bounded window for the Eclipse view. "summary" omits all tool calls
        // on current servers, even when the complete items exist on disk.
        params.put("excludeTurns", true);
        params.put("initialTurnsPage", Map.of(
                "limit", ACTIVITY_PAGE_LIMIT,
                "sortDirection", "desc",
                "itemsView", "full"));
        if (projectScope != null) {
            if (projectScope.workspaceRoot() != null) {
                params.put("cwd", projectScope.workspaceRoot().toString());
            }
            params.putAll(projectScope.permissionsParameters());
        }
        if (modelOverride != null && !modelOverride.isBlank()) {
            params.put("model", modelOverride);
        }
        return resumeRequest(params).thenCompose(envelope ->
                hydrateRecentSession(threadId, envelope.session(), envelope.initialPage()));
    }

    private CompletableFuture<ResumeEnvelope> resumeRequest(Map<String, Object> params) {
        return resumeRequestOnce(params).handle((envelope, error) -> {
            if (error == null) {
                return CompletableFuture.completedFuture(envelope);
            }
            Throwable cause = unwrapCompletion(error);
            if (!params.containsKey("initialTurnsPage") || !isUnsupportedInitialTurnsPage(cause)) {
                return CompletableFuture.<ResumeEnvelope>failedFuture(cause);
            }
            LinkedHashMap<String, Object> compatibleParams = new LinkedHashMap<>(params);
            compatibleParams.remove("initialTurnsPage");
            return resumeRequestOnce(compatibleParams);
        }).thenCompose(future -> future);
    }

    private CompletableFuture<ResumeEnvelope> resumeRequestOnce(Map<String, Object> params) {
        return objectResult(connection.request("thread/resume", params, historyTimeout))
                .thenApply(result -> new ResumeEnvelope(
                        ThreadSession.fromMap(result),
                        JsonValues.object(result.get("initialTurnsPage"))));
    }

    private static boolean isUnsupportedInitialTurnsPage(Throwable error) {
        if (!(error instanceof JsonRpcException rpcError)) {
            return false;
        }
        long code = JsonValues.longValueOrDefault(rpcError.error().get("code"), 0L);
        String message = JsonValues.string(rpcError.error().get("message"));
        return (code == -32600L || code == -32602L)
                && message != null
                && (message.toLowerCase(java.util.Locale.ROOT).contains("initialturnspage")
                    || message.toLowerCase(java.util.Locale.ROOT).contains("itemsview"));
    }

    private CompletableFuture<ThreadSession> hydrateRecentSession(
            String threadId, ThreadSession session, Map<String, Object> initialPage) {
        if (session == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("thread/resume returned no session"));
        }
        if (!JsonValues.array(initialPage.get("data")).isEmpty()) {
            return recentPage(threadId, initialPage, new LinkedHashMap<>(), new java.util.HashSet<>())
                    .thenApply(turns -> session.withThread(withTurns(session.thread(), turns)));
        }
        if (!session.thread().turns().isEmpty()) {
            return CompletableFuture.completedFuture(
                    session.withThread(withTurns(session.thread(), newestTurns(session.thread().turns()))));
        }
        return loadRecentTurns(threadId).handle((turns, error) -> {
            if (error == null && turns != null && !turns.isEmpty()) {
                return CompletableFuture.completedFuture(
                        session.withThread(withTurns(session.thread(), turns)));
            }
            // Empty acknowledged turn pages can coexist with preserved item
            // records. Try them before declaring the restored transcript empty.
            return loadRecentItemsAsTurns(threadId).handle((itemTurns, itemError) -> {
                if (itemError == null && itemTurns != null && !itemTurns.isEmpty()) {
                    return session.withThread(withTurns(session.thread(), itemTurns));
                }
                // Do not fall back to thread/read(includeTurns=true) or rollout-file
                // recovery here. Both can rematerialize the full transcript and recreate
                // the latency problem this path is designed to avoid.
                return session.withThread(markHistoryWindowIncomplete(session.thread()));
            });
        }).thenCompose(future -> future);
    }

    private record ResumeEnvelope(
            ThreadSession session,
            Map<String, Object> initialPage) {
    }

    private CompletableFuture<List<Map<String, Object>>> loadRecentTurns(String threadId) {
        return fullPage(threadId, null).thenCompose(page ->
                recentPage(threadId, page, new LinkedHashMap<>(), new java.util.HashSet<>()))
                .exceptionallyCompose(error -> loadRecentItemsAsTurns(threadId)
                        .exceptionally(unavailable -> List.of())
                        .thenCompose(items -> items.isEmpty() ? loadSummaryTurns(threadId)
                                : CompletableFuture.completedFuture(items)));
    }

    /** Only the most recent persisted turn, to compare local operation display with CLI history. */
    public CompletableFuture<Map<String, Object>> latestActivityTurn(String threadId) {
        return objectResult(connection.request("thread/turns/list", Map.of(
                "threadId", threadId, "limit", 1, "sortDirection", "desc", "itemsView", "full"),
                Duration.ofSeconds(2))).thenApply(page -> {
                    var data = JsonValues.array(page.get("data"));
                    return data.isEmpty() ? Map.of() : JsonValues.object(data.getFirst());
                });
    }

    private CompletableFuture<Map<String, Object>> fullPage(String threadId, String cursor) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("limit", ACTIVITY_PAGE_LIMIT);
        params.put("sortDirection", "desc");
        params.put("itemsView", "full");
        if (cursor != null) params.put("cursor", cursor);
        return objectResult(connection.request("thread/turns/list", params, historyTimeout));
    }

    private CompletableFuture<List<Map<String, Object>>> recentPage(String threadId, Map<String, Object> page,
            LinkedHashMap<String, Map<String, Object>> newest, java.util.Set<String> cursors) {
        int before = newest.size();
        for (Object value : JsonValues.array(page.get("data"))) {
            Map<String, Object> turn = JsonValues.object(value);
            String id = JsonValues.string(turn.get("id"));
            if (!turn.isEmpty()) newest.putIfAbsent(id == null ? "missing:" + newest.size() : id, turn);
            if (newest.size() >= RESUME_TURN_PAGE_LIMIT) break;
        }
        String next = JsonValues.string(page.get("nextCursor"));
        if (newest.size() > before && newest.size() < RESUME_TURN_PAGE_LIMIT
                && next != null && !next.isBlank() && cursors.add(next)) {
            // An older page failing must not discard the already loaded window.
            return fullPage(threadId, next).exceptionally(error -> Map.of())
                    .thenCompose(older -> recentPage(threadId, older, newest, cursors));
        }
        ArrayList<Map<String, Object>> chronological = new ArrayList<>(newest.values());
        java.util.Collections.reverse(chronological);
        List<Map<String, Object>> window = List.copyOf(chronological);
        if (!window.isEmpty() && window.stream().allMatch(turn -> "summary".equals(turn.get("itemsView")))) {
            // Some legacy servers accept but ignore itemsView. Prefer a real
            // item stream to an apparently successful yet operation-free page.
            return loadRecentItemsAsTurns(threadId)
                    .handle((items, error) -> error == null && !items.isEmpty() ? items : window);
        }
        return CompletableFuture.completedFuture(window);
    }

    private CompletableFuture<List<Map<String, Object>>> loadSummaryTurns(String threadId) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("limit", RESUME_TURN_PAGE_LIMIT);
        params.put("sortDirection", "desc");
        params.put("itemsView", "summary");
        return objectResult(connection.request("thread/turns/list", params, historyTimeout))
                .thenApply(result -> chronologicalTurns(JsonValues.array(result.get("data"))));
    }

    private CompletableFuture<List<Map<String, Object>>> loadRecentItemsAsTurns(String threadId) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("limit", 100);
        params.put("sortDirection", "desc");
        return objectResult(connection.request("thread/items/list", params, historyTimeout))
                .thenApply(result -> {
                    LinkedHashMap<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
                    for (Object raw : JsonValues.array(result.get("data"))) {
                        Map<String, Object> entry = JsonValues.object(raw);
                        String turnId = JsonValues.string(entry.get("turnId"));
                        Map<String, Object> item = JsonValues.object(entry.get("item"));
                        if (turnId != null && !turnId.isBlank() && !item.isEmpty()) {
                            grouped.computeIfAbsent(turnId, ignored -> new ArrayList<>()).add(item);
                        }
                    }
                    ArrayList<Map<String, Object>> turns = new ArrayList<>(grouped.size());
                    for (Map.Entry<String, List<Map<String, Object>>> entry : grouped.entrySet()) {
                        // thread/items/list is DESCENDING. Each turn's items are
                        // descending too; reversing only the turn list corrupts
                        // prompt -> reasoning -> response chronology.
                        ArrayList<Map<String, Object>> chronologicalItems =
                                new ArrayList<>(entry.getValue());
                        java.util.Collections.reverse(chronologicalItems);
                        turns.add(Map.of(
                                "id", entry.getKey(),
                                "status", "completed",
                                "itemsView", "full",
                                "items", List.copyOf(chronologicalItems)));
                    }
                    java.util.Collections.reverse(turns);
                    return newestTurns(turns);
                });
    }

    private static List<Map<String, Object>> chronologicalTurns(List<Object> rawTurns) {
        ArrayList<Map<String, Object>> turns = new ArrayList<>();
        for (Object raw : rawTurns == null ? List.of() : rawTurns) {
            Map<String, Object> turn = JsonValues.object(raw);
            if (!turn.isEmpty()) {
                turns.add(turn);
            }
        }
        java.util.Collections.reverse(turns);
        return List.copyOf(turns);
    }

    private static List<Map<String, Object>> newestTurns(List<Map<String, Object>> turns) {
        List<Map<String, Object>> safe = turns == null ? List.of() : turns;
        int start = Math.max(0, safe.size() - RESUME_TURN_PAGE_LIMIT);
        return List.copyOf(safe.subList(start, safe.size()));
    }

    private static ThreadSnapshot withTurns(ThreadSnapshot snapshot, List<Map<String, Object>> turns) {
        ThreadSnapshot safe = snapshot == null ? ThreadSnapshot.empty() : snapshot;
        List<Map<String, Object>> boundedTurns = turns == null ? List.of() : List.copyOf(turns);
        LinkedHashMap<String, Object> raw = new LinkedHashMap<>(safe.raw());
        raw.put("turns", boundedTurns);
        raw.put("historyWindowed", true);
        raw.put("historyWindowTurnLimit", RESUME_TURN_PAGE_LIMIT);
        return new ThreadSnapshot(safe.id(), safe.preview(), safe.name(), safe.modelProvider(), safe.cwd(),
                boundedTurns, JsonValues.immutableObject(raw));
    }

    private static ThreadSnapshot markHistoryWindowIncomplete(ThreadSnapshot snapshot) {
        ThreadSnapshot safe = snapshot == null ? ThreadSnapshot.empty() : snapshot;
        LinkedHashMap<String, Object> raw = new LinkedHashMap<>(safe.raw());
        raw.put("historyWindowed", true);
        raw.put("historyIncomplete", true);
        raw.put("historyRecoveryFailure", "recent-history-api-unavailable");
        return new ThreadSnapshot(safe.id(), safe.preview(), safe.name(), safe.modelProvider(), safe.cwd(),
                safe.turns(), JsonValues.immutableObject(raw));
    }

    private static Throwable unwrapCompletion(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
                && (current instanceof java.util.concurrent.CompletionException
                        || current instanceof java.util.concurrent.ExecutionException)) {
            current = current.getCause();
        }
        return current == null ? error : current;
    }

    public CompletableFuture<ThreadSnapshot> startThread(Path cwd, String model, List<Map<String, Object>> dynamicTools) {
        return startThread(cwd, model, dynamicTools, null);
    }

    public CompletableFuture<ThreadSnapshot> startThread(Path cwd, String model,
            List<Map<String, Object>> dynamicTools, ProjectScope projectScope) {
        return startThreadSession(cwd, model, dynamicTools, projectScope).thenApply(ThreadSession::thread);
    }

    public CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
            List<Map<String, Object>> dynamicTools, ProjectScope projectScope) {
        return startThreadSession(cwd, model, dynamicTools, projectScope, null);
    }

    public CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
            List<Map<String, Object>> dynamicTools, ProjectScope projectScope, String serviceTier) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        if (cwd != null) {
            params.put("cwd", cwd.toAbsolutePath().normalize().toString());
        }
        if (projectScope != null) {
            params.putAll(projectScope.permissionsParameters());
        }
        if (model != null && !model.isBlank()) {
            params.put("model", model);
        }
        if (serviceTier != null && !serviceTier.isBlank()) {
            params.put("serviceTier", serviceTier);
        }
        params.put("serviceName", "updateit_codex_eclipse");
        if (dynamicTools != null && !dynamicTools.isEmpty()) {
            params.put("dynamicTools", List.copyOf(dynamicTools));
        }
        return objectRequestWithServiceTierFallback("thread/start", params, controlTimeout)
                .thenApply(ThreadSession::fromMap);
    }

    public CompletableFuture<Map<String, Object>> startTurn(String threadId, String text, Path cwd,
            String model, String effort, String collaborationMode) {
        return startTurn(threadId, text, cwd, model, effort, collaborationMode, null);
    }

    public CompletableFuture<Map<String, Object>> startTurn(String threadId, String text, Path cwd,
            String model, String effort, String collaborationMode, ProjectScope projectScope) {
        return startTurn(threadId, text, cwd, model, effort, collaborationMode, projectScope, null);
    }

    public CompletableFuture<Map<String, Object>> startTurn(String threadId, String text, Path cwd,
            String model, String effort, String collaborationMode, ProjectScope projectScope, String serviceTier) {
        Objects.requireNonNull(threadId, "threadId");
        Objects.requireNonNull(text, "text");
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("clientUserMessageId", "eclipse-" + System.nanoTime());
        params.put("input", List.of(Map.of("type", "text", "text", text)));
        if (cwd != null) {
            params.put("cwd", cwd.toAbsolutePath().normalize().toString());
        }
        if (projectScope != null) {
            params.putAll(projectScope.permissionsParameters());
        }
        if (model != null && !model.isBlank()) {
            params.put("model", model);
        }
        // serviceTier is sticky across future turns. For a user-facing Fast toggle,
        // override only this turn, explicitly sending "default" when Fast is OFF.
        // Otherwise an existing thread started in priority remains priority forever.
        params.put("serviceTierForTurn", "priority".equals(serviceTier) ? "priority" : "default");
        if (effort != null && !effort.isBlank()) {
            params.put("effort", effort);
        }
        String normalizedMode = collaborationMode == null ? "" : collaborationMode.trim().toLowerCase(Locale.ROOT);
        if ("plan".equals(normalizedMode) || "default".equals(normalizedMode)) {
            if ("plan".equals(normalizedMode) && (model == null || model.isBlank())) {
                throw new IllegalArgumentException("Plan mode requires a selected model");
            }
            LinkedHashMap<String, Object> settings = new LinkedHashMap<>();
            if (model != null && !model.isBlank()) {
                settings.put("model", model);
            }
            settings.put("reasoning_effort", effort == null || effort.isBlank() ? null : effort);
            // Null delegates to Codex's own mode instructions. Avoid hard-coding
            // a developer prompt that may conflict with newer CLI defaults.
            settings.put("developer_instructions", null);
            params.put("collaborationMode", Map.of(
                    "mode", normalizedMode,
                    "settings", settings));
        }
        return startTurnWithTierCompatibility(params);
    }

    /**
     * Modern App Server accepts a non-sticky serviceTierForTurn override.
     * An older protocol may reject that *parameter* before creating a turn;
     * only then retry using its sticky serviceTier parameter. Never resubmit
     * after a transport timeout or any error that could follow tool execution.
     */
    private CompletableFuture<Map<String, Object>> startTurnWithTierCompatibility(
            Map<String, Object> params) {
        return objectResult(connection.request("turn/start", params, controlTimeout))
                .handle((result, error) -> {
                    if (error == null) return CompletableFuture.completedFuture(result);
                    Throwable cause = unwrapCompletion(error);
                    if (!isUnsupportedParameter(cause, "serviceTierForTurn")) {
                        return CompletableFuture.<Map<String, Object>>failedFuture(cause);
                    }
                    LinkedHashMap<String, Object> compatible = new LinkedHashMap<>(params);
                    String tier = JsonValues.string(compatible.remove("serviceTierForTurn"));
                    compatible.put("serviceTier", tier);
                    return objectRequestWithServiceTierFallback("turn/start", compatible, controlTimeout);
                }).thenCompose(future -> future);
    }

    /**
     * Add a user instruction to the current running turn without opening a
     * second turn. The expectedTurnId precondition prevents stale UI gestures
     * from steering a different turn after an asynchronous completion/retry.
     */
    public CompletableFuture<Map<String, Object>> steerTurn(
            String threadId, String expectedTurnId, String text) {
        if (threadId == null || threadId.isBlank()
                || expectedTurnId == null || expectedTurnId.isBlank()
                || text == null || text.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "Steering requires an active thread, active turn and nonempty instruction"));
        }
        return objectResult(connection.request("turn/steer", Map.of(
                "threadId", threadId,
                "expectedTurnId", expectedTurnId,
                "clientUserMessageId", "eclipse-steer-" + System.nanoTime(),
                "input", List.of(Map.of("type", "text", "text", text))), controlTimeout));
    }

    /**
     * Experimental in Codex CLI 0.162.1. Publishes settings only for future
     * captures in this live turn. Does not change the saved thread defaults,
     * existing tool steps, or an inference already in progress.
     * An unavailable or unsupported target is an explicit error, not a no-op.
     */
    public CompletableFuture<Map<String, Object>> updateRunningTurnSettings(
            String threadId, String turnId, String model, String effort, String serviceTier) {
        if (threadId == null || threadId.isBlank() || turnId == null || turnId.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "Updating turn settings requires an active thread and turn ID"));
        }
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", threadId);
        params.put("turnId", turnId);
        if (model != null && !model.isBlank()) {
            params.put("model", model);
        }
        if (effort != null && !effort.isBlank()) {
            params.put("effort", effort);
        }
        // Unlike null (clear and possibly inherit a sticky priority thread
        // setting), "default" explicitly disables priority on this turn.
        params.put("serviceTier", "priority".equals(serviceTier) ? "priority" : "default");
        return objectResult(connection.request("turn/settings/update", params, controlTimeout))
                .thenCompose(response -> {
                    if ("applied".equals(JsonValues.string(response.get("status")))) {
                        return CompletableFuture.completedFuture(response);
                    }
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Codex could not apply settings to the active turn: "
                                    + JsonValues.string(response.get("status"))));
                });
    }

    /** Forks the entire persisted history, without running a turn. */
    public CompletableFuture<ThreadSnapshot> forkThread(String threadId) {
        return forkThread(threadId, null);
    }

    /**
     * Forks through a specific completed turn, inclusive. The parent is never
     * rewritten and the requested turn remains an explicit user selection.
     */
    public CompletableFuture<ThreadSnapshot> forkThread(String threadId, String lastTurnId) {
        String validId = requireThreadId(threadId);
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", validId);
        params.put("excludeTurns", true);
        if (lastTurnId != null) {
            if (lastTurnId.isBlank()) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("A non-empty turn ID is required"));
            }
            params.put("lastTurnId", lastTurnId.strip());
        }
        return objectResult(connection.request("thread/fork", params, historyTimeout))
                .thenApply(result -> {
                    Map<String, Object> thread = JsonValues.object(result.get("thread"));
                    String forkId = JsonValues.string(thread.get("id"));
                    if (forkId == null || forkId.isBlank() || forkId.equals(validId)) {
                        throw new IllegalStateException("thread/fork returned no distinct new thread ID");
                    }
                    return ThreadSnapshot.fromMap(thread);
                });
    }

    /** List up to 50 recent completed turns as non-destructive fork points. */
    public CompletableFuture<List<ThreadForkPoints.Point>> forkPoints(String threadId) {
        return objectResult(connection.request("thread/turns/list", Map.of(
                "threadId", requireThreadId(threadId),
                "limit", 50,
                "sortDirection", "desc",
                // Summary avoids pulling full command output and file-change
                // payloads across 50 turns just to render a history picker.
                "itemsView", "summary"), historyTimeout))
                .thenApply(ThreadForkPoints::fromResponse);
    }

    public CompletableFuture<Map<String, Object>> archiveThread(String threadId) {
        return objectResult(connection.request("thread/archive",
                Map.of("threadId", requireThreadId(threadId)), controlTimeout));
    }

    public CompletableFuture<Map<String, Object>> unarchiveThread(String threadId) {
        return objectResult(connection.request("thread/unarchive",
                Map.of("threadId", requireThreadId(threadId)), controlTimeout));
    }

    public CompletableFuture<Map<String, Object>> renameThread(String threadId, String name) {
        if (name == null || name.isBlank() || name.strip().codePointCount(0, name.strip().length()) > 160) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "Thread title must contain 1 to 160 characters"));
        }
        return objectResult(connection.request("thread/name/set",
                Map.of("threadId", requireThreadId(threadId), "name", name.strip()), controlTimeout));
    }

    /** Experimental: persists default model/effort/tier for subsequent turns, not the active turn. */
    public CompletableFuture<Map<String, Object>> updateThreadDefaults(
            String threadId, String model, String effort, String serviceTier) {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", requireThreadId(threadId));
        if (model != null && !model.isBlank()) params.put("model", model);
        if (effort != null && !effort.isBlank()) params.put("effort", effort);
        // Explicit null clears priority. Omitting serviceTier would preserve stale Fast mode.
        params.put("serviceTier", "priority".equals(serviceTier) ? "priority" : null);
        return objectResult(connection.request("thread/settings/update", params, controlTimeout));
    }

    /**
     * Changes approval prompting on subsequent turns only. Always reasserts
     * the immutable Eclipse Working Projects profile, never a sandbox override.
     * The method is experimental in Codex App Server 0.162.1.
     */
    public CompletableFuture<Map<String, Object>> updateThreadApprovalMode(
            String threadId, String mode, ProjectScope projectScope) {
        Map<String, Object> params = ThreadApprovalSettings.request(threadId, mode, projectScope);
        return objectResult(connection.request("thread/settings/update", params, controlTimeout));
    }

    private static String requireThreadId(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            throw new IllegalArgumentException("An existing Codex thread ID is required");
        }
        return threadId;
    }

    /** Manual context compaction is an asynchronous, turn-like operation. */
    public CompletableFuture<Map<String, Object>> compactThread(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "Compaction requires an existing thread ID"));
        }
        // The result is only an acknowledgement (normally {}). Completion
        // arrives through turn/started and turn/completed notifications.
        return objectResult(connection.request("thread/compact/start",
                Map.of("threadId", threadId), controlTimeout));
    }

    public CompletableFuture<Map<String, Object>> interrupt(String threadId, String turnId) {
        return objectResult(connection.request("turn/interrupt",
                Map.of("threadId", threadId, "turnId", turnId), controlTimeout));
    }

    private static Duration requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private CompletableFuture<Map<String, Object>> objectRequestWithServiceTierFallback(
            String method, Map<String, Object> params, Duration timeout) {
        CompletableFuture<Map<String, Object>> request = objectResult(connection.request(method, params, timeout));
        if (!params.containsKey("serviceTier")) {
            return request;
        }
        return request.handle((result, error) -> {
            if (error == null) {
                return CompletableFuture.completedFuture(result);
            }
            Throwable cause = unwrapCompletion(error);
            if (!isUnsupportedServiceTier(cause)) {
                return CompletableFuture.<Map<String, Object>>failedFuture(cause);
            }
            // Silently discarding an explicitly enabled Fast mode would lie to the
            // user about the speed tier actually being executed.
            if ("priority".equals(params.get("serviceTier"))) {
                return CompletableFuture.<Map<String, Object>>failedFuture(new IllegalStateException(
                        "This Codex CLI does not support Fast mode (serviceTier=priority). "
                        + "Update the Codex CLI or turn Fast mode off.", cause));
            }
            LinkedHashMap<String, Object> compatibleParams = new LinkedHashMap<>(params);
            compatibleParams.remove("serviceTier");
            return objectResult(connection.request(method, compatibleParams, timeout));
        }).thenCompose(future -> future);
    }

    private static boolean isUnsupportedServiceTier(Throwable error) {
        return isUnsupportedParameter(error, "serviceTier");
    }

    private static boolean isUnsupportedParameter(Throwable error, String parameter) {
        if (!(error instanceof JsonRpcException rpcError)) return false;
        long code = JsonValues.longValueOrDefault(rpcError.error().get("code"), 0L);
        String message = JsonValues.string(rpcError.error().get("message"));
        return (code == -32600L || code == -32602L) && message != null
                && message.toLowerCase(Locale.ROOT).replace("_", "")
                        .contains(parameter.toLowerCase(Locale.ROOT).replace("_", ""));
    }

    private static CompletableFuture<Map<String, Object>> objectResult(CompletableFuture<Object> future) {
        return future.thenApply(JsonValues::object);
    }

    @Override
    public void close() {
        connection.close();
    }
}
