package jp.updateit.editroom.mcchappy.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.StringReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class JsonRpcAdversarialLimitsTestMain {
    private JsonRpcAdversarialLimitsTestMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "sink".equals(args[0])) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in))) {
                while (reader.readLine() != null) {
                    // Deliberately consume requests without answering them.
                }
            }
            return;
        }
        if (args.length == 1 && "blocked".equals(args[0])) {
            Thread.sleep(30_000L);
            return;
        }

        testLimitedLineDrainsOversizeInput();
        testStdoutOversizeFrameIsRecoverable();
        testOutboundMessageLimit();
        testBlockedWriterCloseCompletesQueuedWrites();
        testPendingRequestLimit();
        System.out.println("JSON-RPC ADVERSARIAL LIMIT TEST PASSED");
    }

    private static void testLimitedLineDrainsOversizeInput() throws Exception {
        PushbackReader reader = new PushbackReader(new StringReader("12345\r\nok\n"), 1);
        try {
            JsonRpcConnection.readLimitedLine(reader, 4, "test");
            throw new AssertionError("oversize line was accepted");
        } catch (Exception expected) {
            require(expected.getMessage().contains("exceeded 4"), "unexpected oversize diagnostic");
        }
        require("ok".equals(JsonRpcConnection.readLimitedLine(reader, 4, "test")),
                "reader did not recover after draining the oversize line");
    }

    private static void testStdoutOversizeFrameIsRecoverable() throws Exception {
        PushbackReader reader = new PushbackReader(new StringReader("12345\nok\n"), 1);
        try {
            JsonRpcConnection.readLimitedLine(reader, 4, "App Server stdout", 64);
            throw new AssertionError("oversize stdout frame was accepted");
        } catch (Exception expected) {
            require(expected.getMessage().contains("exceeded 4"), "unexpected oversize diagnostic");
        }
        require("ok".equals(JsonRpcConnection.readLimitedLine(reader, 4, "App Server stdout", 64)),
                "stdout reader did not resynchronize to the next frame");
    }

    private static void testOutboundMessageLimit() throws Exception {
        String executable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java")
                .toString();
        Process process = new ProcessBuilder(
                executable,
                "-cp",
                System.getProperty("java.class.path"),
                JsonRpcAdversarialLimitsTestMain.class.getName(),
                "sink").start();
        JsonRpcListener listener = new JsonRpcListener() {
            @Override
            public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                return CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }
        };
        try (JsonRpcConnection connection = new JsonRpcConnection(process, listener)) {
            String oversized = "x".repeat(2_100_000);
            CompletableFuture<Object> rejected = connection.request(
                    "test/oversized", Map.of("payload", oversized), Duration.ofSeconds(5));
            try {
                rejected.get(2, TimeUnit.SECONDS);
                throw new AssertionError("oversized outbound message unexpectedly completed");
            } catch (ExecutionException expected) {
                require(String.valueOf(expected.getCause().getMessage()).contains("outbound retention limit"),
                        "unexpected outbound limit error: " + expected.getCause());
            }
            require(connection.pendingRequestCount() == 0,
                    "oversized outbound request leaked a pending slot");
            try {
                connection.request("x".repeat(257), Map.of(), Duration.ofSeconds(1));
                throw new AssertionError("oversized method was accepted");
            } catch (IllegalArgumentException expected) {
                require(expected.getMessage().contains("JSON-RPC method"),
                        "unexpected method validation error");
            }
            try {
                connection.request(" test/whitespace", Map.of(), Duration.ofSeconds(1));
                throw new AssertionError("whitespace-padded method was accepted");
            } catch (IllegalArgumentException expected) {
                require(expected.getMessage().contains("JSON-RPC method"),
                        "unexpected whitespace method validation error");
            }
        } finally {
            process.destroyForcibly();
        }
    }

    private static void testBlockedWriterCloseCompletesQueuedWrites() throws Exception {
        String executable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java")
                .toString();
        Process process = new ProcessBuilder(
                executable,
                "-cp",
                System.getProperty("java.class.path"),
                JsonRpcAdversarialLimitsTestMain.class.getName(),
                "blocked").start();
        JsonRpcListener listener = new JsonRpcListener() {
            @Override
            public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                return CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }
        };
        JsonRpcConnection connection = new JsonRpcConnection(process, listener);
        ArrayList<CompletableFuture<Void>> writes = new ArrayList<>();
        String payload = "x".repeat(1_000_000);
        try {
            for (int index = 0; index < 6; index++) {
                writes.add(connection.notify("test/write", Map.of("index", index, "payload", payload)));
            }
            Thread.sleep(100L);
            long started = System.nanoTime();
            connection.close();
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            require(elapsedMillis < 4_000L,
                    "connection close stalled behind a blocked writer: " + elapsedMillis + "ms");
            for (CompletableFuture<Void> write : writes) {
                require(write.isDone(), "queued write future remained incomplete after close");
            }
        } finally {
            connection.close();
            process.destroyForcibly();
        }
    }

    private static void testPendingRequestLimit() throws Exception {
        String executable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java")
                .toString();
        Process process = new ProcessBuilder(
                executable,
                "-cp",
                System.getProperty("java.class.path"),
                JsonRpcAdversarialLimitsTestMain.class.getName(),
                "sink").start();
        JsonRpcListener listener = new JsonRpcListener() {
            @Override
            public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                return CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }
        };
        try (JsonRpcConnection connection = new JsonRpcConnection(process, listener)) {
            ArrayList<CompletableFuture<Object>> pending = new ArrayList<>();
            for (int index = 0; index < 256; index++) {
                pending.add(connection.request("test/hold", Map.of("index", index), Duration.ofSeconds(30)));
                if ((index & 7) == 7) {
                    Thread.sleep(5L);
                }
            }
            require(connection.pendingRequestCount() == 256,
                    "pending request count was not bounded at 256");
            CompletableFuture<Object> overflow = connection.request(
                    "test/overflow", Map.of(), Duration.ofSeconds(30));
            try {
                overflow.get(2, TimeUnit.SECONDS);
                throw new AssertionError("overflow request unexpectedly completed");
            } catch (ExecutionException expected) {
                require(String.valueOf(expected.getCause().getMessage()).contains("Too many pending"),
                        "unexpected overflow error: " + expected.getCause());
            }
            for (CompletableFuture<Object> future : pending) {
                require(!future.isDone(), "held request completed before connection close");
            }
        } finally {
            process.destroyForcibly();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
