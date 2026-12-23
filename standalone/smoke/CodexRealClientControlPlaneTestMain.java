package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Integration test of the production Java client's no-login control-plane path. */
public final class CodexRealClientControlPlaneTestMain {
    private CodexRealClientControlPlaneTestMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || !("--mock".equals(args[0]) || "--codex".equals(args[0]))) {
            throw new IllegalArgumentException("Usage: --mock <mock-app-server.py> | --codex <codex-bin>");
        }
        Path testRoot = Files.createTempDirectory("eclipse-appserver-java-");
        Path project = Files.createDirectories(testRoot.resolve("project"));
        Path home = Files.createDirectories(testRoot.resolve("codex-home"));
        Files.writeString(project.resolve("README.md"), "Temporary Java client protocol smoke.\n");
        List<String> command = "--mock".equals(args[0])
                ? List.of("python3", args[1]) : List.of(args[1], "app-server");
        AtomicReference<Throwable> protocolError = new AtomicReference<>();
        try (CodexAppServerClient client = CodexAppServerClient.launch(command, project,
                new JsonRpcListener() {
                    @Override
                    public void onProtocolError(String line, Throwable error) {
                        protocolError.compareAndSet(null, new AssertionError("App Server protocol: " + line, error));
                    }
                }, Duration.ofSeconds(25), Duration.ofSeconds(25),
                Map.of("CODEX_HOME", home.toString()))) {
            Map<String, Object> hello = client.initialize(
                    "codex_eclipse_ci_java", "Codex for Eclipse Java Client Smoke", "0.13.8")
                    .get(25, TimeUnit.SECONDS);
            require(hello.get("userAgent") instanceof String, "initialize userAgent missing");
            client.accountRead().get(25, TimeUnit.SECONDS);
            ThreadSession started = client.startThreadSession(project, null, List.of(), null)
                    .get(25, TimeUnit.SECONDS);
            String id = started.thread().id();
            require(id != null && !id.isBlank(), "thread/start id missing");
            ThreadSnapshot read = client.threadRead(id, false).get(25, TimeUnit.SECONDS);
            require(id.equals(read.id()), "thread/read mismatch");
            client.renameThread(id, "Java client smoke").get(25, TimeUnit.SECONDS);
            client.archiveThread(id).get(25, TimeUnit.SECONDS);
            awaitHistory(client, project, id, true);
            client.unarchiveThread(id).get(25, TimeUnit.SECONDS);
            awaitHistory(client, project, id, false);
            require(protocolError.get() == null, "Protocol parse failure: " + protocolError.get());
            System.out.println("JAVA CODEX CLIENT CONTROL PLANE PASSED (thread=" + id + ")");
        } finally {
            // The sandbox's CODEX_HOME and cwd are disposable and never the
            // real user's Codex identity or working tree.
            try (var paths = Files.walk(testRoot)) {
                ArrayList<Path> sorted = new ArrayList<>(paths.toList());
                sorted.sort(Comparator.reverseOrder());
                for (Path path : sorted) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void awaitHistory(CodexAppServerClient client, Path project,
            String threadId, boolean archived) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            ThreadHistoryPage page = client.threadHistory(project, null, 25, archived)
                    .get(25, TimeUnit.SECONDS);
            if (page.entries().stream().anyMatch(entry -> threadId.equals(entry.id()))) {
                return;
            }
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("thread not visible in " + (archived ? "archived" : "active") + " history");
    }

    private static void require(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
