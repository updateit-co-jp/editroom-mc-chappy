package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

public final class ProjectScopeReconnectTestMain {
    private ProjectScopeReconnectTestMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected mock executable path");
        }
        Path mockExecutable = Path.of(args[0]).toAbsolutePath().normalize();
        Path workspace = Files.createTempDirectory("codex-scope-reconnect");
        Path projectA = Files.createDirectories(workspace.resolve("APRJ"));
        Path projectB = Files.createDirectories(workspace.resolve("BPRJ"));
        ProjectScope scopeA = new ProjectScope(workspace,
                List.of(new ProjectScope.ProjectRoot("APRJ", projectA)), true);
        ProjectScope scopeB = new ProjectScope(workspace,
                List.of(new ProjectScope.ProjectRoot("BPRJ", projectB)), true);
        AtomicReference<ProjectScope> selectedScope = new AtomicReference<>(scopeA);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CodexExecutableResolver resolver = new CodexExecutableResolver() {
            @Override
            Resolution resolve() {
                return new Resolution(mockExecutable, false, "scope reconnect mock");
            }

            @Override
            boolean isManagedMode() {
                return false;
            }
        };
        CodexUiService service = new CodexUiService(resolver, executor, selectedScope::get);
        try {
            service.addListener(new CodexUiService.Listener() {
                @Override
                public void onNotification(String method, Map<String, Object> params) {
                    // No-op.
                }

                @Override
                public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                    return CompletableFuture.completedFuture(Map.of("decision", "accept"));
                }

                @Override
                public void onStatus(String status) {
                    // No-op.
                }

                @Override
                public void onError(String message, Throwable error) {
                    throw new AssertionError(message, error);
                }
            });

            service.connect().get(10, TimeUnit.SECONDS);
            long firstGeneration = service.connectionGeneration();
            selectedScope.set(scopeB);
            ThreadSnapshot thread = service.startThread(workspace, "mock-codex", List.of(), scopeB)
                    .get(10, TimeUnit.SECONDS);
            require(thread != null && thread.id() != null, "Thread must start after scope reconnect");
            require(service.connectionGeneration() > firstGeneration,
                    "Scope change must establish a fresh App Server connection");
            List<Object> roots = JsonValues.array(thread.raw().get("runtimeWorkspaceRoots"));
            require(roots.equals(List.of(projectB.toString())),
                    "Fresh thread must use only the newly selected project root: " + roots);
            // Allow for CI process-start latency without masking a hung reconnect.
            // A stale replacement connection still times out and fails this check.
            require(service.accountRead().get(15, TimeUnit.SECONDS) != null,
                    "Replacement connection must remain usable after the old process closes");
            ThreadSession overridden = service.resumeThreadSession(
                    thread.id(), "history-model", scopeB).get(10, TimeUnit.SECONDS);
            require("history-model".equals(overridden.model()),
                    "UI service must forward the explicit resume model override");

            long secondGeneration = service.connectionGeneration();
            ProjectScope workspaceOnlyReads = new ProjectScope(workspace,
                    List.of(new ProjectScope.ProjectRoot("BPRJ", projectB)), true, false);
            selectedScope.set(workspaceOnlyReads);
            service.startThread(workspace, "mock-codex", List.of(), workspaceOnlyReads)
                    .get(10, TimeUnit.SECONDS);
            require(service.connectionGeneration() > secondGeneration,
                    "Read-policy change must establish a fresh App Server connection");
            System.out.println("PROJECT SCOPE RECONNECT TEST PASSED");
        } finally {
            service.close();
            executor.shutdownNow();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
