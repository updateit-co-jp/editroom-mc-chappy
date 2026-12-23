package jp.updateit.editroom.mcchappy.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jface.preference.IPreferenceStore;

import jp.updateit.editroom.mcchappy.core.AgentsMdSupport;
import jp.updateit.editroom.mcchappy.core.ContextModeInstructions;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Exercises the actual service, JSON-RPC client and mock process, without a model call. */
public final class AgentsMdRuntimeTestMain {
    private static final String INITIAL = "fixture-workspace-v1: 日本語の指示を保持する。\r\n";
    private static final String UPDATED = "fixture-workspace-v2: changed after connection.\n";
    private static final String CUSTOM = "fixture-custom: quotes ' \" and $ remain literal.\n";

    private AgentsMdRuntimeTestMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected mock executable path");
        Path executable = Path.of(args[0]).toAbsolutePath().normalize();
        Path workspace = Files.createTempDirectory("codex-agents-runtime-");
        Path project = Files.createDirectories(workspace.resolve("project"));
        ProjectScope scope = new ProjectScope(workspace,
                List.of(new ProjectScope.ProjectRoot("project", project)), true, false);
        Path agents = workspace.resolve("AGENTS.md");
        Path custom = Files.createDirectories(workspace.resolve("outside-selected-projects"))
                .resolve("O'Hara & 日本語 instructions.txt");
        IPreferenceStore store = CodexPlugin.requireDefault().getPreferenceStore();
        Files.writeString(agents, "\uFEFF" + INITIAL, StandardCharsets.UTF_8);
        Files.writeString(custom, CUSTOM, StandardCharsets.UTF_8);
        select(store, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE, "");

        try (Connection first = new Connection(executable, scope)) {
            first.service.connect().get(15, TimeUnit.SECONDS);
            require(first.service.agentsMdStatus().contains(agents.toString()), "Loaded path must be visible");
            require(!first.service.agentsMdStatus().contains(INITIAL), "Status must not expose the file body");
            Files.writeString(agents, UPDATED, StandardCharsets.UTF_8);
            String thread = first.service.startThread(workspace, "mock-codex", List.of(), scope)
                    .get(15, TimeUnit.SECONDS).id();
            first.turn(thread, "First request", "default", INITIAL, UPDATED, scope);

            // Apply affects a newly created worker; the existing worker keeps its
            // own immutable instructions, including on capacity continuation.
            select(store, PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM, custom.toString());
            first.turn(thread, "Existing worker continues", "plan", INITIAL, CUSTOM, scope);
            try (Connection second = new Connection(executable, scope)) {
                second.service.connect().get(15, TimeUnit.SECONDS);
                String secondThread = second.service.startThread(workspace, "mock-codex", List.of(), scope)
                        .get(15, TimeUnit.SECONDS).id();
                second.turn(secondThread, "New worker uses chosen file", "default", CUSTOM, INITIAL, scope);
                require(second.service.agentsMdStatus().contains(custom.toString()), "Custom path must be visible");
            }
            require(first.service.isConnected(), "A separate worker must remain connected");

            first.service.disconnect();
            first.service.connect().get(15, TimeUnit.SECONDS);
            // Resume exercises the same path used when continuing an old history
            // thread; the mock owns this historical thread in every process.
            first.service.resumeThreadSession("thr_paginated_plan", "mock-codex", scope)
                    .get(15, TimeUnit.SECONDS);
            first.turn("thr_paginated_plan", "Resumed thread request", "plan", CUSTOM, INITIAL, scope);
        }

        // A missing implicit file is optional and does not pollute the prompt.
        Files.delete(agents);
        select(store, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE, "");
        try (Connection missing = new Connection(executable, scope)) {
            missing.service.connect().get(15, TimeUnit.SECONDS);
            require(missing.service.agentsMdStatus().contains("not found"), "Missing implicit file is reported");
            String thread = missing.service.startThread(workspace, "mock-codex", List.of(), scope)
                    .get(15, TimeUnit.SECONDS).id();
            missing.turn(thread, "Without optional instructions", "default", null,
                    "<codex-eclipse-agents-md", scope);
        }

        // Fail before launching anything if an explicitly selected file vanished.
        select(store, PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM, custom + ".missing");
        try (Connection invalid = new Connection(executable, scope)) {
            try {
                invalid.service.connect().get(15, TimeUnit.SECONDS);
                throw new AssertionError("Missing custom file must fail startup");
            } catch (ExecutionException expected) {
                require(causeMessage(expected).contains("does not exist"), "Actionable file error required");
            }
            require(invalid.resolutions.get() == 0, "Invalid instructions must fail before runtime resolution");
            require(!invalid.service.isConnected(), "Failed load must not retain a connected client");
        }

        verifyCapturedSelection(executable, scope, agents, custom, store);
        select(store, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE, "");
        System.out.println("AGENTS.MD STARTUP, RESUME, PLAN, SNAPSHOT ISOLATION AND HISTORY TEST PASSED");
    }

    private static void verifyCapturedSelection(Path executable, ProjectScope scope, Path agents,
            Path custom, IPreferenceStore store) throws Exception {
        Files.writeString(agents, INITIAL, StandardCharsets.UTF_8);
        select(store, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE, "");
        try (Connection connection = new Connection(executable, scope)) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            connection.executor.submit(() -> {
                entered.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) throw new AssertionError("Worker gate timed out");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            });
            require(entered.await(15, TimeUnit.SECONDS), "Worker must reach test gate");
            CompletableFuture<Void> connecting;
            try {
                connecting = connection.service.connect();
                require(!connecting.isDone(), "File loading must be scheduled off the calling thread");
                select(store, PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM, custom.toString());
            } finally {
                release.countDown();
            }
            connecting.get(15, TimeUnit.SECONDS);
            require(connection.service.agentsMdStatus().contains(agents.toString()),
                    "An in-flight connection must use its captured source selection");
        }
    }

    private static void select(IPreferenceStore store, String source, String path) {
        store.setValue(PreferenceConstants.AGENTS_MD_SOURCE, source);
        store.setValue(PreferenceConstants.AGENTS_MD_CUSTOM_PATH, path);
    }

    private static String causeMessage(Throwable error) {
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null) messages.append(cause.getMessage()).append('\n');
        }
        return messages.toString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Connection implements AutoCloseable {
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        final AtomicInteger resolutions = new AtomicInteger();
        final BlockingQueue<Map<String, Object>> completed = new LinkedBlockingQueue<>();
        final CodexUiService service;

        Connection(Path executable, ProjectScope scope) {
            CodexExecutableResolver resolver = new CodexExecutableResolver() {
                @Override Resolution resolve() {
                    resolutions.incrementAndGet();
                    return new Resolution(executable, false, "AGENTS snapshot test");
                }
                @Override boolean isManagedMode() { return false; }
            };
            service = new CodexUiService(resolver, executor, () -> scope);
            service.addListener(new CodexUiService.Listener() {
                @Override public void onNotification(String method, Map<String, Object> params) {
                    if ("turn/completed".equals(method)) completed.add(params);
                }
                @Override public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                    return CompletableFuture.completedFuture(Map.of("decision", "decline"));
                }
                @Override public void onStatus(String status) { }
                @Override public void onError(String message, Throwable error) { }
            });
        }

        void turn(String thread, String prompt, String mode, String expected, String excluded,
                ProjectScope scope) throws Exception {
            // The shared mock selects its approval scenario by a keyword, which
            // also occurs in the normal scope preamble. Scope remains enforced
            // through the production service's actual permissions parameters.
            String input = ContextModeInstructions.augment(prompt);
            service.startTurn(thread, input, scope.workspaceRoot(), "mock-codex", "high", mode, scope)
                    .get(15, TimeUnit.SECONDS);
            Map<String, Object> event = completed.poll(15, TimeUnit.SECONDS);
            require(event != null, "Turn must complete through the actual JSON-RPC service");
            Map<String, Object> turn = JsonValues.object(event.get("turn"));
            Map<String, Object> user = JsonValues.array(turn.get("items")).stream()
                    .map(JsonValues::object).filter(item -> "userMessage".equals(item.get("type")))
                    .findFirst().orElseThrow();
            String wire = JsonValues.string(JsonValues.object(JsonValues.array(user.get("content")).get(0))
                    .get("text"));
            require(wire.startsWith(prompt), "The user's words must remain first");
            require(expected == null || wire.contains(expected), "Selected startup instructions missing");
            require(excluded == null || !wire.contains(excluded), "A different snapshot leaked into this worker");
            require(AgentsMdSupport.strip(wire).equals(input), "Only injected instructions may be hidden");
            ThreadSnapshot history = service.readThreadWindow(thread).get(15, TimeUnit.SECONDS);
            List<ThreadTranscriptFormatter.TurnTranscript> turns = ThreadTranscriptFormatter.turns(history);
            List<ThreadTranscriptFormatter.Message> users = turns.get(turns.size() - 1).userMessages();
            require(users.size() == 1 && users.get(0).text().equals(prompt),
                    "Saved history must display the original task without instruction blocks");
            require(!scope.allowOutsideWorkspaceReads(), "Instruction loading must not broaden file permissions");
        }

        @Override public void close() {
            service.close();
            executor.shutdownNow();
        }
    }
}
