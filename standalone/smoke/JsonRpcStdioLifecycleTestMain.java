package jp.updateit.editroom.mcchappy.core;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.PushbackReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Native-process tests of half-closed pipes and late server responses. */
public final class JsonRpcStdioLifecycleTestMain {
    private JsonRpcStdioLifecycleTestMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            if ("--eof-child".equals(args[0])) {
                System.out.close();
                Thread.sleep(10_000L); // Deliberately alive with a closed stdout.
                return;
            }
            if ("--late-child".equals(args[0])) {
                runLateChild();
                return;
            }
            if ("--malformed-child".equals(args[0])) {
                runMalformedChild();
                return;
            }
        }
        verifyLiveChildClosesStdout();
        verifyLateResponseIgnoredButUnknownIdReported();
        verifyMalformedResponseFailsWithoutSuccess();
        verifyOversizedUnterminatedStdoutCannotHangReader();
        verifyIgnoredGracefulTerminationEscalates();
        System.out.println("JSON-RPC STDOUT EOF, LATE REPLY AND MALFORMED RESPONSE TESTS PASSED");
    }

    private static Process child(String mode) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java")
                .toString();
        return new ProcessBuilder(List.of(java, "-cp", System.getProperty("java.class.path"),
                JsonRpcStdioLifecycleTestMain.class.getName(), mode)).start();
    }

    private static void verifyLiveChildClosesStdout() throws Exception {
        Process child = child("--eof-child");
        CountDownLatch closed = new CountDownLatch(1);
        try (JsonRpcConnection rpc = new JsonRpcConnection(child, new JsonRpcListener() {
            @Override public void onClosed(int code, Throwable failure) { closed.countDown(); }
        })) {
            long started = System.nanoTime();
            try {
                rpc.request("initialize", Map.of(), Duration.ofSeconds(6))
                        .get(6, TimeUnit.SECONDS);
                throw new AssertionError("EOF unexpectedly completed the pending RPC");
            } catch (ExecutionException expected) {
                String description = String.valueOf(expected.getCause());
                if (!description.contains("stdout closed")) {
                    throw new AssertionError("Expected fail-closed stdout diagnostics: " + description);
                }
            }
            if (!closed.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("Missing transport closure callback after EOF");
            }
            if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 4_000L) {
                throw new AssertionError("EOF left the run waiting for the whole RPC timeout");
            }
            if (rpc.pendingRequestCount() != 0) {
                throw new AssertionError("EOF leaked a pending RPC slot");
            }
        } finally {
            child.destroyForcibly();
        }
    }

    private static void verifyLateResponseIgnoredButUnknownIdReported() throws Exception {
        Process child = child("--late-child");
        AtomicInteger protocolErrors = new AtomicInteger();
        CountDownLatch unexpectedSeen = new CountDownLatch(1);
        try (JsonRpcConnection rpc = new JsonRpcConnection(child, new JsonRpcListener() {
            @Override public void onProtocolError(String line, Throwable cause) {
                protocolErrors.incrementAndGet();
                unexpectedSeen.countDown();
            }
        })) {
            try {
                rpc.request("smoke/late", Map.of(), Duration.ofMillis(80))
                        .get(2, TimeUnit.SECONDS);
                throw new AssertionError("Slow server unexpectedly responded before deadline");
            } catch (ExecutionException expected) {
                if (!(expected.getCause() instanceof TimeoutException)) {
                    throw new AssertionError("Expected timed-out RPC", expected);
                }
            }
            Object reply = rpc.request("smoke/ping", Map.of(), Duration.ofSeconds(3))
                    .get(3, TimeUnit.SECONDS);
            if (!Boolean.TRUE.equals(JsonValues.object(reply).get("ok"))) {
                throw new AssertionError("Valid follow-up RPC did not complete");
            }
            if (!unexpectedSeen.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("Genuinely unknown response must be reported");
            }
            Thread.sleep(50L);
            if (protocolErrors.get() != 1) {
                throw new AssertionError("Late timed-out response was mistaken for a protocol violation: "
                        + protocolErrors.get());
            }
        } finally {
            child.destroyForcibly();
        }
    }

    private static void verifyMalformedResponseFailsWithoutSuccess() throws Exception {
        Process child = child("--malformed-child");
        AtomicInteger protocolErrors = new AtomicInteger();
        CountDownLatch malformedObserved = new CountDownLatch(3);
        try (JsonRpcConnection rpc = new JsonRpcConnection(child, new JsonRpcListener() {
            @Override public void onProtocolError(String line, Throwable cause) {
                protocolErrors.incrementAndGet();
                malformedObserved.countDown();
            }
        })) {
            for (int index = 0; index < 3; index++) {
                try {
                    rpc.request("smoke/malformed", Map.of(), Duration.ofSeconds(2))
                            .get(3, TimeUnit.SECONDS);
                    throw new AssertionError("Invalid RPC response completed as success");
                } catch (ExecutionException expected) {
                    if (!String.valueOf(expected.getCause()).contains("Invalid JSON-RPC response")) {
                        throw new AssertionError("Missing invalid-envelope diagnostic", expected);
                    }
                }
            }
            // The request future completes before onProtocolError is called on the
            // reader thread. Waiting for get() alone races the observer assertion.
            if (!malformedObserved.await(2, TimeUnit.SECONDS)
                    || protocolErrors.get() != 3 || rpc.pendingRequestCount() != 0) {
                throw new AssertionError("Malformed envelopes did not fail/release all RPCs");
            }
        } finally {
            child.destroyForcibly();
        }
    }

    private static void verifyOversizedUnterminatedStdoutCannotHangReader() throws Exception {
        class EndlessReader extends Reader {
            private int reads;
            @Override public int read(char[] buffer, int offset, int length) throws IOException {
                if (++reads > 100) throw new IOException("Attempted to drain an endless stdout frame");
                buffer[offset] = 'X';
                return 1;
            }
            @Override public void close() { }
        }
        EndlessReader endless = new EndlessReader();
        try (PushbackReader reader = new PushbackReader(endless, 1)) {
            try {
                // A small drain budget models the production cap: an unterminated frame
                // must stop draining and report failure rather than read forever.
                JsonRpcConnection.readLimitedLine(reader, 8, "App Server stdout", 16);
                throw new AssertionError("Oversized unterminated stdout frame was accepted");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("exceeded 8 characters")) {
                    throw new AssertionError("Reader hung draining an unterminated frame", expected);
                }
            }
        }
    }

    private static void verifyIgnoredGracefulTerminationEscalates() throws Exception {
        Process actual = child("--eof-child");
        AtomicInteger forceCalls = new AtomicInteger();
        // Models a native executable that ignores SIGTERM/Process.destroy().
        Process stubborn = new Process() {
            @Override public OutputStream getOutputStream() { return actual.getOutputStream(); }
            @Override public InputStream getInputStream() { return actual.getInputStream(); }
            @Override public InputStream getErrorStream() { return actual.getErrorStream(); }
            @Override public int waitFor() throws InterruptedException { return actual.waitFor(); }
            @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
                return actual.waitFor(timeout, unit);
            }
            @Override public int exitValue() { return actual.exitValue(); }
            @Override public void destroy() { /* Ignore graceful shutdown. */ }
            @Override public Process destroyForcibly() {
                forceCalls.incrementAndGet();
                actual.destroyForcibly();
                return this;
            }
            @Override public boolean isAlive() { return actual.isAlive(); }
        };
        CountDownLatch fault = new CountDownLatch(1);
        try (JsonRpcConnection rpc = new JsonRpcConnection(stubborn, new JsonRpcListener() {
            @Override public void onClosed(int code, Throwable cause) {
                fault.countDown();
                throw new IllegalStateException("Simulated SWT listener failure");
            }
        })) {
            CompletableFuture<Object> outstanding = rpc.request("smoke/pending", Map.of(),
                    Duration.ofSeconds(8));
            require(fault.await(3, TimeUnit.SECONDS), "Half-closed child must fail the transport");
            try {
                outstanding.get(2, TimeUnit.SECONDS);
                throw new AssertionError("An abnormal closure must fail pending requests");
            } catch (ExecutionException expected) {
                require(String.valueOf(expected.getCause()).contains("stdout closed"),
                        "A failing observer must not hide the original EOF cause");
            }
            require(actual.waitFor(5, TimeUnit.SECONDS),
                    "Transport closure did not force a stubborn child to terminate");
            require(forceCalls.get() > 0,
                    "Graceful termination alone is insufficient for a stubborn native process");
        } finally {
            actual.destroyForcibly();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void runMalformedChild() throws Exception {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));
             PrintWriter output = new PrintWriter(System.out, true, StandardCharsets.UTF_8)) {
            int index = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                Object id = MiniJson.parseObject(line).get("id");
                if (index == 0) output.println(MiniJson.stringify(Map.of("id", id)));
                else if (index == 1) output.println(MiniJson.stringify(Map.of("id", id,
                        "result", Map.of(), "error", Map.of("code", -32000))));
                else output.println(MiniJson.stringify(Map.of("id", id, "error", Map.of())));
                index++;
            }
        }
    }

    private static void runLateChild() throws Exception {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));
             PrintWriter output = new PrintWriter(System.out, true, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                Map<String, Object> request = MiniJson.parseObject(line);
                String method = JsonValues.string(request.get("method"));
                if ("smoke/late".equals(method)) Thread.sleep(350L);
                output.println(MiniJson.stringify(Map.of(
                        "id", request.get("id"), "result", Map.of("ok", true))));
                if ("smoke/ping".equals(method)) {
                    output.println(MiniJson.stringify(Map.of(
                            "id", 987_654, "result", Map.of("unexpected", true))));
                }
            }
        }
    }
}
