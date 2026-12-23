import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import jp.updateit.editroom.mcchappy.core.CodexAppServerClient;
import jp.updateit.editroom.mcchappy.core.JsonRpcException;
import jp.updateit.editroom.mcchappy.core.JsonRpcListener;
import jp.updateit.editroom.mcchappy.core.ProtocolAdapters;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryPage;
import jp.updateit.editroom.mcchappy.core.ThreadApprovalSettings;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter;
import jp.updateit.editroom.mcchappy.core.UnifiedDiffApplier;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.AccountReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.LoginStartResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelListResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitsReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadListResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

public final class SmokeTestMain {
    private SmokeTestMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: SmokeTestMain <mock-app-server.py>");
        }
        verifyLegacyRolloutRecovery();

        StringBuilder streamed = new StringBuilder();
        CountDownLatch completed = new CountDownLatch(6);
        AtomicReference<Throwable> callbackError = new AtomicReference<>();
        AtomicBoolean dynamicToolItemSeen = new AtomicBoolean();
        AtomicBoolean requestUserInputSeen = new AtomicBoolean();
        CountDownLatch compactionFinished = new CountDownLatch(1);

        JsonRpcListener listener = new JsonRpcListener() {
            @Override
            public void onNotification(String method, Map<String, Object> params) {
                try {
                    if (method.equals("item/agentMessage/delta")) {
                        streamed.append(String.valueOf(params.getOrDefault("delta", "")));
                    }
                    if (method.equals("item/started")) {
                        Map<String, Object> item = jp.updateit.editroom.mcchappy.core.JsonValues.object(params.get("item"));
                        if ("dynamicToolCall".equals(item.get("type"))) {
                            dynamicToolItemSeen.set(true);
                        }
                    }
                    if (method.equals("turn/completed")) {
                        completed.countDown();
                        Map<String, Object> turn = jp.updateit.editroom.mcchappy.core.JsonValues.object(params.get("turn"));
                        if (String.valueOf(turn.get("id")).startsWith("turn_compact_")) {
                            compactionFinished.countDown();
                        }
                    }
                } catch (Throwable error) {
                    callbackError.set(error);
                    while (completed.getCount() > 0) {
                        completed.countDown();
                    }
                }
            }

            @Override
            public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                if (request.method().endsWith("requestApproval")) {
                    return CompletableFuture.completedFuture(Map.of("decision", "accept"));
                }
                if ("item/tool/requestUserInput".equals(request.method())) {
                    requestUserInputSeen.set(true);
                    Map<String, Object> questions = jp.updateit.editroom.mcchappy.core.JsonValues.object(
                            jp.updateit.editroom.mcchappy.core.JsonValues.array(request.params().get("questions")).get(0));
                    require("db_strategy".equals(questions.get("id")), "request_user_input question mismatch");
                    return CompletableFuture.completedFuture(Map.of(
                            "answers", Map.of(
                                    "db_strategy", Map.of(
                                            "answers", List.of("PostgreSQL/Oracle compatible")))));
                }
                if ("item/tool/call".equals(request.method())) {
                    require("eclipse_ide".equals(request.params().get("namespace")), "dynamic tool namespace mismatch");
                    require("get_problems".equals(request.params().get("tool")), "dynamic tool name mismatch");
                    Map<String, Object> arguments = jp.updateit.editroom.mcchappy.core.JsonValues.object(
                            request.params().get("arguments"));
                    require(arguments.get("path") instanceof String path && !path.isBlank(),
                            "dynamic tool path is missing");
                    return CompletableFuture.completedFuture(Map.of(
                            "contentItems", List.of(Map.of("type", "inputText", "text", "No Eclipse problems")),
                            "success", true));
                }
                return CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }

            @Override
            public void onProtocolError(String line, Throwable error) {
                callbackError.set(new AssertionError("Protocol error for line: " + line, error));
                while (completed.getCount() > 0) {
                    completed.countDown();
                }
            }
        };

        Path work = Files.createTempDirectory("codex-eclipse-smoke-");
        Files.writeString(work.resolve("sample.txt"), "one\ntwo\n");
        List<String> command = List.of("python3", args[0]);
        try (CodexAppServerClient client = CodexAppServerClient.launch(command, work, listener)) {
            Map<String, Object> init = client.initialize(
                    "updateit_codex_eclipse_smoke",
                    "Codex for Eclipse Smoke Test",
                    "0.13.8").get(5, TimeUnit.SECONDS);
            require("mock-codex-app-server/0.2".equals(init.get("userAgent")), "initialize failed: " + init);

            AccountReadResult accountBefore = client.accountRead().get(5, TimeUnit.SECONDS);
            require(accountBefore.account().type() == null && accountBefore.requiresOpenaiAuth(),
                    "unexpected initial account: " + accountBefore);
            LoginStartResult login = client.loginChatGpt().get(5, TimeUnit.SECONDS);
            require(login.authUrl() != null, "login did not return authUrl");
            LoginStartResult deviceLogin = client.loginChatGptDeviceCode().get(5, TimeUnit.SECONDS);
            require("https://example.invalid/device".equals(deviceLogin.verificationUrl()),
                    "device login did not return verificationUrl");
            require("MOCK-CODE".equals(deviceLogin.userCode()),
                    "device login did not return userCode");
            AccountReadResult accountAfter = client.accountRead().get(5, TimeUnit.SECONDS);
            require("mock@example.invalid".equals(accountAfter.account().email()), "login state not applied");
            RateLimitsReadResult limits = client.accountRateLimitsRead().get(5, TimeUnit.SECONDS);
            require(limits.rateLimits().secondary().windowDurationMins() == 10080L,
                    "weekly rate-limit window was not returned");
            require(limits.rateLimits().secondary().usedPercent() == 73L,
                    "weekly rate-limit usage was not parsed");

            ModelListResult models = client.modelList().get(5, TimeUnit.SECONDS);
            require(models.data().size() == 3, "model/list returned unexpected models");
            require(ProtocolAdapters.reasoningEfforts(models.data().get(0)).equals(List.of("low", "medium", "high")),
                    "reasoning effort mapping failed");
            require(models.data().get(0).raw().containsKey("upgrade")
                            && models.data().get(0).raw().get("upgrade") == null,
                    "nullable model fields were not preserved");
            requireUnmodifiable(models.data().get(0).raw(), "model raw map");

            ThreadListResult list = client.threadList(null, null, 25).get(5, TimeUnit.SECONDS);
            require(!list.data().isEmpty(), "thread/list returned no history");
            require(list.data().get(0).raw().containsKey("gitInfo")
                            && list.data().get(0).raw().get("gitInfo") == null,
                    "nullable thread fields were not preserved");
            requireUnmodifiable(list.data().get(0).raw(), "thread raw map");

            ThreadHistoryPage firstHistoryPage = client.threadHistory(null, null, 20).get(5, TimeUnit.SECONDS);
            require(firstHistoryPage.entries().size() == 20, "history page size was not bounded");
            require(firstHistoryPage.nextCursor() != null, "history pagination cursor was not returned");
            require(firstHistoryPage.entries().stream().allMatch(entry -> entry.title().codePointCount(0, entry.title().length()) <= 161),
                    "history title was not compacted");
            require(firstHistoryPage.entries().stream().anyMatch(entry -> entry.title().endsWith("…")),
                    "large history preview was not truncated");
            ThreadHistoryPage.Entry historicalEntry = firstHistoryPage.entries().stream()
                    .filter(entry -> "thr_history_1".equals(entry.id()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("historical thread was not listed"));
            require("history-model".equals(historicalEntry.model()),
                    "thread/list did not retain the historical model");
            require("high".equals(historicalEntry.reasoningEffort()),
                    "thread/list did not retain the historical reasoning effort");
            ThreadHistoryPage secondHistoryPage = client.threadHistory(null, firstHistoryPage.nextCursor(), 20)
                    .get(5, TimeUnit.SECONDS);
            require(!secondHistoryPage.entries().isEmpty(), "second history page was empty");
            require(firstHistoryPage.entries().stream().noneMatch(entry -> entry.id().equals(secondHistoryPage.entries().get(0).id())),
                    "history cursor did not advance");

            // Fork-point discovery uses paginated thread/turns/list, not thread/resume.
            var forkPoints = client.forkPoints("thr_paginated_plan").get(5, TimeUnit.SECONDS);
            require(forkPoints.size() == 1 && "turn_paginated_plan".equals(forkPoints.get(0).turnId())
                            && forkPoints.get(0).preview().contains("Plan this legacy change"),
                    "completed fork points were not loaded from the read-only turns API");
            ThreadSnapshot pointFork = client.forkThread("thr_history_1", "turn_history_1")
                    .get(5, TimeUnit.SECONDS);
            require(pointFork.id() != null && !pointFork.id().equals("thr_history_1"),
                    "point-in-time fork must create a new thread");
            ThreadSnapshot pointForkRead = client.threadRead(pointFork.id(), true).get(5, TimeUnit.SECONDS);
            require(pointForkRead.turns().size() == 1
                            && "turn_history_1".equals(pointForkRead.turns().get(0).get("id")),
                    "lastTurnId must omit later turns but retain the selected turn");
            require(client.threadRead("thr_history_1", false).get(5, TimeUnit.SECONDS).id().equals("thr_history_1"),
                    "fork must never rewrite or remove the parent thread");
            try {
                client.forkThread("thr_history_1", "nonexistent-turn").get(5, TimeUnit.SECONDS);
                throw new AssertionError("an unknown turn must not be silently converted into a full fork");
            } catch (java.util.concurrent.ExecutionException expected) {
                require(expected.getCause() instanceof JsonRpcException,
                        "missing lastTurnId must fail at the server");
            }

            // Thread lifecycle: no extra turn is created, archive list must be server-filtered.
            ThreadSnapshot fork = client.forkThread("thr_history_1").get(5, TimeUnit.SECONDS);
            require(fork.id() != null && !fork.id().equals("thr_history_1"),
                    "fork must have a distinct persisted thread ID");
            client.renameThread(fork.id(), "Review branch").get(5, TimeUnit.SECONDS);
            client.updateThreadDefaults(fork.id(), "history-model", "high", "priority")
                    .get(5, TimeUnit.SECONDS);
            client.updateThreadDefaults(fork.id(), "mock-codex", "medium", null)
                    .get(5, TimeUnit.SECONDS);
            // Changes only approval prompting; the fixed Eclipse permissions
            // profile is reasserted and sandboxPolicy must never be present.
            ProjectScope managedScope = new ProjectScope(work, List.of(
                    new ProjectScope.ProjectRoot("example", work)), true);
            client.updateThreadApprovalMode(fork.id(), "prompt", managedScope)
                    .get(5, TimeUnit.SECONDS);
            client.updateThreadApprovalMode(fork.id(), "no-escalation", managedScope)
                    .get(5, TimeUnit.SECONDS);
            Map<String, Object> noEscalation = client.threadRead(fork.id(), false)
                    .get(5, TimeUnit.SECONDS).raw();
            require("never".equals(noEscalation.get("approvalPolicy"))
                            && ProjectScope.PERMISSION_PROFILE.equals(noEscalation.get("permissions")),
                    "approval policy must preserve the fixed Eclipse permission profile");
            for (String invalidMode : List.of("danger-full-access", "never", "workspace-write", "")) {
                try {
                    ThreadApprovalSettings.request(fork.id(), invalidMode, managedScope);
                    throw new AssertionError("Unsafe/unknown approval mode accepted: " + invalidMode);
                } catch (IllegalArgumentException expected) {
                    // Reject locally before any RPC is sent.
                }
            }
            try {
                ThreadApprovalSettings.request(fork.id(), "prompt",
                        managedScope.withPermissionProfile("danger-full-access"));
                throw new AssertionError("Foreign permission profile was accepted");
            } catch (IllegalArgumentException expected) {
                // No arbitrary profile routing.
            }
            require(ThreadApprovalSettings.request(fork.id(), "prompt", managedScope)
                            .keySet().equals(java.util.Set.of("threadId", "permissions", "approvalPolicy")),
                    "approval settings must not contain sandbox or cwd overrides");
            ThreadSnapshot updatedFork = client.threadRead(fork.id(), true).get(5, TimeUnit.SECONDS);
            require("Review branch".equals(updatedFork.raw().get("name")),
                    "thread/name/set title was not saved");
            require("mock-codex".equals(updatedFork.raw().get("model"))
                            && "medium".equals(updatedFork.raw().get("reasoningEffort"))
                            && updatedFork.raw().containsKey("serviceTier")
                            && updatedFork.raw().get("serviceTier") == null,
                    "thread/settings/update must clear priority tier explicitly");
            require(updatedFork.turns().size() == 2,
                    "fork must retain persisted parent turns without starting a new turn");
            client.archiveThread(fork.id()).get(5, TimeUnit.SECONDS);
            require(client.threadHistory(null, null, 25, true).get(5, TimeUnit.SECONDS)
                            .entries().stream().anyMatch(entry -> fork.id().equals(entry.id())),
                    "archived thread was not listed in archived history");
            require(client.threadHistory(null, null, 25, false).get(5, TimeUnit.SECONDS)
                            .entries().stream().noneMatch(entry -> fork.id().equals(entry.id())),
                    "archived thread leaked into active history");
            client.unarchiveThread(fork.id()).get(5, TimeUnit.SECONDS);
            require(client.threadHistory(null, null, 25, false).get(5, TimeUnit.SECONDS)
                            .entries().stream().anyMatch(entry -> fork.id().equals(entry.id())),
                    "restored fork was not listed in active history");
            require(client.threadHistory(null, null, 25, true).get(5, TimeUnit.SECONDS)
                            .entries().stream().noneMatch(entry -> fork.id().equals(entry.id())),
                    "restored fork must disappear from archived history");

            ThreadSession historicalSession = client.resumeThreadSession("thr_history_1", null)
                    .get(5, TimeUnit.SECONDS);
            require("history-model".equals(historicalSession.model()),
                    "thread/resume must restore the historical model: " + historicalSession);
            require("high".equals(historicalSession.reasoningEffort()),
                    "thread/resume must restore the historical reasoning effort: " + historicalSession);
            ThreadSnapshot resumed = historicalSession.thread();
            require(Boolean.TRUE.equals(resumed.raw().get("historyWindowed")),
                    "thread/resume must expose only a bounded UI history window");
            require(resumed.turns().size() <= 20,
                    "thread/resume history window exceeded the App Server page limit");
            String history = ThreadTranscriptFormatter.format(resumed);
            require(history.contains("Previous question") && history.contains("Previous answer"),
                    "thread history formatting failed: " + history);
            require(history.contains("Preserve this plan when the thread is resumed"),
                    "resumed history did not retain the saved Plan: " + history);
            var historyTurns = ThreadTranscriptFormatter.turns(resumed);
            require(historyTurns.size() == 2, "history must retain both saved turns");
            require(historyTurns.get(0).activityMessages().stream()
                            .anyMatch(message -> message.text().contains("Inspecting context")),
                    "commentary must be grouped into turn activity");
            require(historyTurns.get(0).activityMessages().stream()
                            .anyMatch(message -> message.text().contains("context-mode/search")),
                    "MCP use must be grouped into turn activity");
            require(historyTurns.get(0).responseMessages().size() == 1
                            && historyTurns.get(0).responseMessages().get(0).text().contains("Previous answer"),
                    "only the final answer must remain outside turn activity");
            require(historyTurns.get(1).responseMessages().stream()
                            .anyMatch(message -> message.role() == ThreadTranscriptFormatter.Role.PLAN),
                    "resumed Plan was not restored as a Plan response");

            // A background-running thread must be displayable without sending
            // thread/resume to a second App Server process.
            ThreadSnapshot readOnlyPlan = client.readThreadWindow("thr_paginated_plan")
                    .get(5, TimeUnit.SECONDS);
            require(Boolean.TRUE.equals(readOnlyPlan.raw().get("historyWindowed"))
                            && readOnlyPlan.turns().size() <= 20,
                    "read-only thread history must use bounded pages");
            require(ThreadTranscriptFormatter.latestPlan(readOnlyPlan) != null,
                    "read-only history must retain the Plan without resuming the thread");

            for (ThreadSnapshot window : java.util.List.of(
                    client.readThreadWindow("thr_history_41").get(5, TimeUnit.SECONDS),
                    client.resumeThreadSession("thr_history_41", null).get(5, TimeUnit.SECONDS).thread())) {
                var paged = ThreadTranscriptFormatter.turns(window);
                require(paged.size() == 20, "must page the last twenty full turns");
                for (int i = 0; i < 20; i++) {
                    var turn = paged.get(i);
                    require(turn.id().equals("paged_" + (i + 3)) && turn.activityMessages().size() == 2,
                            "full history must keep tools and chronological page order");
                }
            }

            ThreadSnapshot itemOnly = client.readThreadWindow("thr_items_only")
                    .get(5, TimeUnit.SECONDS);
            var itemOnlyTurns = ThreadTranscriptFormatter.turns(itemOnly);
            require(itemOnlyTurns.size() == 2, "item-only fallback must return two turns");
            String itemOnlyText = ThreadTranscriptFormatter.format(itemOnly);
            require(itemOnlyText.indexOf("Question first") < itemOnlyText.indexOf("Answer second")
                        && itemOnlyText.indexOf("Answer second") < itemOnlyText.indexOf("Next question")
                        && itemOnlyText.indexOf("Next question") < itemOnlyText.indexOf("Next answer"),
                    "item-only descending history lost chronological order: " + itemOnlyText);

            ThreadSnapshot emptyPageFallback = client.readThreadWindow("thr_empty_turn_page")
                    .get(5, TimeUnit.SECONDS);
            require(ThreadTranscriptFormatter.turns(emptyPageFallback).size() == 2,
                    "acknowledged but empty turn page lost item-level history");
            ThreadSession emptyPageResume = client.resumeThreadSession("thr_empty_turn_page", null)
                    .get(5, TimeUnit.SECONDS);
            require(ThreadTranscriptFormatter.turns(emptyPageResume.thread()).size() == 2,
                    "resume must recover item history when turn pages are empty");

            ThreadSession paginatedSession = client.resumeThreadSession("thr_paginated_plan", null)
                    .get(5, TimeUnit.SECONDS);
            String paginatedPlan = ThreadTranscriptFormatter.latestPlan(paginatedSession.thread());
            require(paginatedPlan != null && paginatedPlan.contains("Recover paginated history"),
                    "paginated thread history did not restore its Plan: " + paginatedPlan);
            require(!paginatedSession.thread().turns().isEmpty(),
                    "paginated thread history returned no turns");

            ThreadSession overriddenSession = client.resumeThreadSession(
                    "thr_history_1", "mock-codex", null).get(5, TimeUnit.SECONDS);
            require("mock-codex".equals(overriddenSession.model()),
                    "explicit resume override was not applied");

            List<Map<String, Object>> dynamicTools = List.of(Map.of(
                    "type", "namespace",
                    "name", "eclipse_ide",
                    "description", "Eclipse IDE tools",
                    "tools", List.of(Map.of(
                            "type", "function",
                            "name", "get_problems",
                            "description", "Read Eclipse problems",
                            "deferLoading", false,
                            "inputSchema", Map.of(
                                    "type", "object",
                                    "properties", Map.of(),
                                    "required", List.of(),
                                    "additionalProperties", false)))));
            ThreadSession startedSession = client.startThreadSession(
                    work, "mock-codex", dynamicTools, null, "priority")
                    .get(5, TimeUnit.SECONDS);
            ThreadSnapshot thread = startedSession.thread();
            require(thread.id() != null, "thread/start did not return an id");
            ThreadSession secondNewSession = client.startThreadSession(
                    work, "mock-codex", List.of(), null).get(5, TimeUnit.SECONDS);
            require(!thread.id().equals(secondNewSession.thread().id()),
                    "two fresh thread/start requests must never share a thread ID");
            require("mock-codex".equals(startedSession.model()),
                    "thread/start did not return the effective model");
            require("medium".equals(startedSession.reasoningEffort()),
                    "thread/start did not return the effective reasoning effort");
            Map<String, Object> steerStart = client.startTurn(thread.id(), "steer transport smoke",
                    work, "mock-codex", "medium", "default").get(5, TimeUnit.SECONDS);
            String activeTurnId = jp.updateit.editroom.mcchappy.core.JsonValues.nestedString(steerStart, "turn", "id");
            require(activeTurnId != null, "steer fixture must start an active turn");
            Map<String, Object> updated = client.updateRunningTurnSettings(
                    thread.id(), activeTurnId, "history-model", "high", "priority")
                    .get(5, TimeUnit.SECONDS);
            require("applied".equals(updated.get("status")),
                    "turn/settings/update did not acknowledge live model, effort and tier");
            try {
                client.updateRunningTurnSettings(
                        thread.id(), "stale-turn", "history-model", "high", null)
                        .get(5, TimeUnit.SECONDS);
                throw new AssertionError("Stale live turn settings must fail explicitly");
            } catch (java.util.concurrent.ExecutionException expected) {
                require(expected.getCause() instanceof IllegalStateException
                                && expected.getCause().getMessage().contains("targetUnavailable"),
                        "Stale settings RPC must preserve targetUnavailable status");
            }
            try {
                client.steerTurn(thread.id(), "different-turn", "incorrect target")
                        .get(5, TimeUnit.SECONDS);
                throw new AssertionError("turn/steer must reject stale turn IDs");
            } catch (java.util.concurrent.ExecutionException expected) {
                require(expected.getCause() instanceof JsonRpcException,
                        "stale turn precondition should surface JSON-RPC error");
            }
            var steered = client.steerTurn(thread.id(), activeTurnId, "new priority")
                    .get(5, TimeUnit.SECONDS);
            require(activeTurnId.equals(steered.get("turnId")),
                    "turn/steer did not acknowledge the expected active turn");
            waitUntil(() -> streamed.toString().contains("steering=new priority"), 5,
                    "steered instruction was not processed in the active turn");
            try {
                client.startTurn(thread.id(), "mutation overload must not retry", work,
                        "mock-codex", "medium", "default").get(5, TimeUnit.SECONDS);
                throw new AssertionError("An overloaded mutating turn/start must not be automatically replayed");
            } catch (java.util.concurrent.ExecutionException expected) {
                require(expected.getCause() instanceof JsonRpcException rpc
                                && ((Number) rpc.error().get("code")).longValue() == -32001L,
                        "Overloaded mutating turn/start must propagate the original JSON-RPC error");
            }
            client.startTurn(thread.id(), "fast tier smoke", work, "mock-codex", "medium", "default", null, "priority")
                    .get(5, TimeUnit.SECONDS);
            client.startTurn(thread.id(), "fast off smoke", work, "mock-codex", "medium", "default", null, null)
                    .get(5, TimeUnit.SECONDS);
            client.startTurn(thread.id(), "legacy priority tier fallback", work, "mock-codex", "medium", "default", null, "priority")
                    .get(5, TimeUnit.SECONDS);
            client.startTurn(thread.id(), "legacy service tier fallback", work, "mock-codex", "medium", "default", null, null)
                    .get(5, TimeUnit.SECONDS);
            try {
                client.startTurn(thread.id(), "fast tier unsupported", work, "mock-codex", "medium", "default", null, "priority")
                        .get(5, TimeUnit.SECONDS);
                throw new AssertionError("unsupported Fast mode must not be silently ignored");
            } catch (java.util.concurrent.ExecutionException expected) {
                require(expected.getCause() != null && expected.getCause().getMessage() != null
                                && expected.getCause().getMessage().contains("Fast mode"),
                        "unsupported Fast mode error is not actionable: " + expected.getCause());
            }
            client.startTurn(thread.id(), "eclipse tool smoke", work, "mock-codex", "medium", "default")
                    .get(5, TimeUnit.SECONDS);
            waitUntil(() -> streamed.toString().contains("No Eclipse problems"), 5,
                    "dynamic Eclipse tool response did not complete");
            client.startTurn(thread.id(), "approval smoke test", work, "mock-codex", "medium", "default")
                    .get(5, TimeUnit.SECONDS);
            waitUntil(() -> streamed.toString().contains("approval=accept"), 5, "command approval did not complete");
            client.startTurn(thread.id(), "user input smoke", work, "mock-codex", "medium", "default")
                    .get(5, TimeUnit.SECONDS);
            waitUntil(() -> streamed.toString().contains("user_input=PostgreSQL/Oracle compatible"), 5,
                    "request_user_input answer did not complete");
            client.startTurn(thread.id(), "produce a plan", work, "mock-codex", "high", "plan")
                    .get(5, TimeUnit.SECONDS);
            waitUntil(() -> streamed.toString().contains("<proposed_plan>"), 5, "plan mode response did not complete");
            client.startTurn(thread.id(), "implement after plan", work, "mock-codex", "high", "default")
                    .get(5, TimeUnit.SECONDS);
            waitUntil(() -> streamed.toString().contains("implement after plan"), 5,
                    "Agent/Default mode did not resume implementation after Plan mode");
            client.startTurn(thread.id(), "file change", work, "mock-codex", "high", "default")
                    .get(5, TimeUnit.SECONDS);
            require(completed.await(5, TimeUnit.SECONDS), "turns did not complete");
            if (callbackError.get() != null) {
                throw new AssertionError(callbackError.get());
            }
            String output = streamed.toString();
            require(dynamicToolItemSeen.get(), "dynamicToolCall lifecycle item was not emitted");
            require(requestUserInputSeen.get(), "request_user_input lifecycle request was not emitted");
            require(output.contains("user_input=PostgreSQL/Oracle compatible"),
                    "structured request_user_input response was not applied: " + output);
            require(output.contains("implement after plan"),
                    "Default collaboration mode did not clear stale Plan behavior: " + output);
            require(output.contains("No Eclipse problems"), "dynamic tool response was not applied: " + output);
            require(output.contains("approval=accept"), "approval response was not applied: " + output);
            require(output.contains("日本語OK"), "UTF-8 stream failed: " + output);
            require(output.contains("<proposed_plan>") && output.contains("{\"mode\":\"plan\"}"),
                    "plan mode and fenced JSON response were not streamed: " + output);
            // End-to-end compaction transport: ack != completion, events
            // carry the turn status and result. A user turn MUST NOT be sent.
            Map<String, Object> compactAck = client.compactThread(thread.id()).get(5, TimeUnit.SECONDS);
            require(compactAck.isEmpty(), "compaction RPC must acknowledge without a turn result");
            require(compactionFinished.await(5, TimeUnit.SECONDS),
                    "thread/compact/start did not emit a terminal notification");
            try {
                client.compactThread("unknown-thread").get(5, TimeUnit.SECONDS);
                throw new AssertionError("Compaction must reject an unknown thread");
            } catch (java.util.concurrent.ExecutionException expected) {
                require(expected.getCause() instanceof JsonRpcException,
                        "Invalid compaction target must preserve JSON-RPC failure");
            }
            ThreadSnapshot compactedThread = client.threadRead(thread.id(), true).get(5, TimeUnit.SECONDS);
            require(compactedThread.turns().stream().anyMatch(t -> t.get("items") instanceof List<?> rawItems
                            && rawItems.stream().anyMatch(item -> item instanceof Map<?, ?> m
                                    && "contextCompaction".equals(m.get("type")))),
                    "thread/compact/start did not persist contextCompaction without a user prompt");
            ThreadSnapshot completedThread = client.threadRead(thread.id(), true).get(5, TimeUnit.SECONDS);
            require(ThreadTranscriptFormatter.messages(completedThread).stream()
                            .anyMatch(message -> message.role() == ThreadTranscriptFormatter.Role.PLAN),
                    "persisted proposed plan was not projected as a plan message");
            require("one\nchanged\n".equals(Files.readString(work.resolve("sample.txt"))),
                    "approved file change was not written by mock server");
        } finally {
            Files.deleteIfExists(work.resolve("sample.txt"));
            Files.deleteIfExists(work);
        }

        LinkedHashMap<String, Object> nullableError = new LinkedHashMap<>();
        nullableError.put("message", "mock error");
        nullableError.put("data", null);
        JsonRpcException rpcError = new JsonRpcException(nullableError);
        require(rpcError.error().containsKey("data") && rpcError.error().get("data") == null,
                "nullable JSON-RPC error data was not preserved");
        requireUnmodifiable(rpcError.error(), "JSON-RPC error map");

        String original = "one\ntwo\n";
        String diff = "--- a/sample.txt\n+++ b/sample.txt\n@@ -1,2 +1,2 @@\n one\n-two\n+changed\n";
        require("one\nchanged\n".equals(UnifiedDiffApplier.apply(original, diff)), "unified diff apply failed");
        System.out.println("SMOKE TEST PASSED");
    }

    private static void requireUnmodifiable(Map<String, Object> value, String label) {
        try {
            value.put("mustFail", Boolean.TRUE);
            throw new AssertionError(label + " is mutable");
        } catch (UnsupportedOperationException expected) {
            // Expected.
        }
    }

    private static void waitUntil(BooleanSupplier condition, int timeoutSeconds, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10L);
        }
        require(condition.getAsBoolean(), message);
    }

    private static void verifyLegacyRolloutRecovery() throws Exception {
        Path codexHome = Files.createTempDirectory("codex-eclipse-legacy-history-");
        Path rolloutDirectory = codexHome.resolve("sessions/2025/01/05");
        Files.createDirectories(rolloutDirectory);
        Path rollout = rolloutDirectory.resolve("rollout-2025-01-05T00-00-00-legacy-thread.jsonl");
        Files.writeString(rollout, String.join("\n",
                "{\"type\":\"session_meta\",\"payload\":{\"id\":\"legacy-thread\",\"cwd\":\"/tmp/legacy-project\",\"model_provider\":\"openai\"}}",
                "{\"type\":\"turn_context\",\"payload\":{\"model\":\"history-model\",\"reasoning_effort\":\"high\"}}",
                "{\"type\":\"response_item\",\"payload\":{\"type\":\"message\",\"role\":\"user\",\"content\":[{\"type\":\"input_text\",\"text\":\"Create a legacy implementation Plan\"}]}}",
                "{\"type\":\"response_item\",\"payload\":{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\"<proposed_plan>\\n1. Recover this pre-upgrade Plan.\\n</proposed_plan>\"}]}}") + "\n");

        Class<?> recoveryClass = Class.forName("jp.updateit.editroom.mcchappy.core.ThreadHistoryRecovery");
        Method recover = recoveryClass.getDeclaredMethod("recoverMissingHistory",
                ThreadSnapshot.class, String.class, Path.class);
        recover.setAccessible(true);
        ThreadSnapshot recovered = (ThreadSnapshot) recover.invoke(null,
                ThreadSnapshot.empty(), "legacy-thread", codexHome);
        String plan = ThreadTranscriptFormatter.latestPlan(recovered);
        require(plan != null && plan.contains("Recover this pre-upgrade Plan"),
                "legacy rollout fallback did not recover the Plan: " + plan);
        require(Boolean.TRUE.equals(recovered.raw().get("historyRecovered")),
                "legacy rollout fallback did not mark the recovered history");
        require("history-model".equals(recovered.raw().get("model")),
                "legacy rollout fallback did not recover the model");

        ThreadSnapshot partial = ThreadSnapshot.fromMap(Map.of(
                "id", "legacy-thread",
                "turns", List.of(Map.of(
                        "id", "partial-turn",
                        "status", "completed",
                        "items", List.of(Map.of(
                                "type", "agentMessage",
                                "phase", "final_answer",
                                "text", "Partial projected response without the Plan"))))));
        ThreadSnapshot supplemented = (ThreadSnapshot) recover.invoke(null,
                partial, "legacy-thread", codexHome);
        require(ThreadTranscriptFormatter.latestPlan(supplemented).contains("Recover this pre-upgrade Plan"),
                "legacy rollout fallback did not supplement a partially projected thread");
        require(Boolean.TRUE.equals(supplemented.raw().get("historyPlanRecovered")),
                "partial history Plan recovery was not marked");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
