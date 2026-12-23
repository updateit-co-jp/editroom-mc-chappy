package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class JsonRpcExitDiagnosticsTestMain {
    private JsonRpcExitDiagnosticsTestMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "child".equals(args[0])) {
            System.err.println("mock fatal App Server argument error");
            System.err.flush();
            Thread.sleep(150L);
            System.exit(2);
            return;
        }

        String executable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java")
                .toString();
        List<String> command = List.of(
                executable,
                "-cp",
                System.getProperty("java.class.path"),
                JsonRpcExitDiagnosticsTestMain.class.getName(),
                "child");
        Process process = new ProcessBuilder(command).start();
        JsonRpcListener listener = new JsonRpcListener() {
            @Override
            public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                return CompletableFuture.completedFuture(Map.of());
            }
        };
        try (JsonRpcConnection connection = new JsonRpcConnection(process, listener)) {
            try {
                connection.request("initialize", Map.of(), Duration.ofSeconds(5))
                        .get(5, TimeUnit.SECONDS);
                throw new AssertionError("request unexpectedly completed");
            } catch (ExecutionException expected) {
                Throwable cause = expected.getCause();
                String message = cause == null ? "" : String.valueOf(cause.getMessage());
                require(message.contains("code 2"), "exit code is missing from diagnostics: " + message);
                require(message.contains("mock fatal App Server argument error"),
                        "stderr tail is missing from diagnostics: " + message);
            }
        }
        System.out.println("JSON-RPC EXIT DIAGNOSTICS TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
