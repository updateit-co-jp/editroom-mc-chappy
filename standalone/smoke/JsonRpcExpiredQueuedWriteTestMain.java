package jp.updateit.editroom.mcchappy.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Prevent an RPC that has timed out while queued from being sent later. */
public final class JsonRpcExpiredQueuedWriteTestMain {
    private JsonRpcExpiredQueuedWriteTestMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--child".equals(args[0])) {
            runChild();
            return;
        }
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java").toString();
        Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                JsonRpcExpiredQueuedWriteTestMain.class.getName(), "--child")
                .start();
        List<String> receivedMethods = new CopyOnWriteArrayList<>();
        JsonRpcListener listener = new JsonRpcListener() {
            @Override
            public void onNotification(String method, Map<String, Object> params) {
                if ("smoke/received".equals(method)) {
                    receivedMethods.add(JsonValues.string(params.get("name")));
                }
            }
        };
        try (JsonRpcConnection connection = new JsonRpcConnection(process, listener)) {
            // Saturate the OS pipe: the child deliberately does not read stdin
            // until after the second RPC's deadline has elapsed.
            String payload = "X".repeat(1_000_000);
            CompletableFuture<Object> first = connection.request("smoke/large",
                    Map.of("payload", payload), Duration.ofSeconds(5));
            CompletableFuture<Object> expired = connection.request("smoke/expired",
                    Map.of("payload", "should-not-be-sent"), Duration.ofMillis(100));
            try {
                expired.get(3, TimeUnit.SECONDS);
                throw new AssertionError("Queued RPC did not time out");
            } catch (ExecutionException expected) {
                if (!(expected.getCause() instanceof TimeoutException)) {
                    throw new AssertionError("Expected RPC deadline, got " + expected.getCause());
                }
            }
            first.get(5, TimeUnit.SECONDS);
            // The writer has drained its queue and the child has had ample time
            // to report a leaked expired message, if one was sent.
            Thread.sleep(150);
            if (!receivedMethods.contains("smoke/large")) {
                throw new AssertionError("Test child did not receive the large request");
            }
            if (receivedMethods.contains("smoke/expired")) {
                throw new AssertionError("Timed-out queued write reached the App Server");
            }
            if (connection.pendingRequestCount() != 0) {
                throw new AssertionError("Pending slot leaked after queue cancellation");
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        System.out.println("JSON-RPC EXPIRED QUEUED WRITE TEST PASSED");
    }

    private static void runChild() throws Exception {
        Thread.sleep(700);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                System.in, StandardCharsets.UTF_8));
             PrintWriter writer = new PrintWriter(System.out, true, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                Map<String, Object> message = MiniJson.parseObject(line);
                String method = JsonValues.string(message.get("method"));
                writer.println(MiniJson.stringify(Map.of("method", "smoke/received",
                        "params", Map.of("name", method))));
                writer.println(MiniJson.stringify(Map.of("id", message.get("id"),
                        "result", Map.of("ok", true))));
            }
        }
    }
}
