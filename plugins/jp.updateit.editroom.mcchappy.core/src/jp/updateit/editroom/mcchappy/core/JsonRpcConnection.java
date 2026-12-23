package jp.updateit.editroom.mcchappy.core;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PushbackReader;
import java.lang.reflect.Array;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.Set;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class JsonRpcConnection implements Closeable {
    private final Process process;
    private final BufferedWriter writer;
    private final JsonRpcListener listener;
    private final AtomicLong nextId = new AtomicLong(1);
    private final ConcurrentHashMap<String, PendingRequest> pending = new ConcurrentHashMap<>();
    private final java.util.Set<CompletableFuture<Object>> pendingRetryWaits = ConcurrentHashMap.newKeySet();
    private final java.util.Set<PendingWrite> pendingWrites = ConcurrentHashMap.newKeySet();
    private final Semaphore pendingSlots = new Semaphore(MAX_PENDING_REQUESTS);
    private final Semaphore writerRetainedChars = new Semaphore(MAX_WRITER_RETAINED_CHARS);
    private final ExecutorService readerExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "codex-jsonrpc-reader");
        thread.setDaemon(true);
        return thread;
    });
    private final ThreadPoolExecutor writerExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_WRITER_QUEUE_SIZE),
            runnable -> {
                Thread thread = new Thread(runnable, "codex-jsonrpc-writer");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "codex-jsonrpc-timeouts");
        thread.setDaemon(true);
        return thread;
    });
    private static final int OVERLOAD_MAX_RETRIES = 4;
    private static final long OVERLOAD_INITIAL_BACKOFF_MILLIS = 50L;
    private static final long OVERLOAD_MAX_BACKOFF_MILLIS = 800L;
    private static final int STDERR_TAIL_MAX_LINES = 24;
    private static final int STDERR_TAIL_MAX_CHARS = 12_000;
    static final int MAX_STDOUT_LINE_CHARS = 64 * 1024 * 1024;
    // Upper bound on how much of an oversize stdout frame is discarded while
    // resynchronizing to the next newline. Beyond this the stream is treated
    // as unusable and the connection is closed, so a child that never emits
    // LF cannot wedge the reader thread indefinitely.
    static final int MAX_OVERSIZE_DRAIN_CHARS = 128 * 1024 * 1024;
    static final int MAX_STDERR_LINE_CHARS = 64 * 1024;
    private static final int MAX_PROTOCOL_DIAGNOSTIC_CHARS = 4_096;
    private static final int MAX_ERROR_MESSAGE_CHARS = 2_048;
    private static final int MAX_PENDING_REQUESTS = 256;
    private static final int MAX_WRITER_QUEUE_SIZE = 16;
    private static final int MAX_OUTBOUND_MESSAGE_CHARS = 2 * 1024 * 1024;
    private static final int MAX_WRITER_RETAINED_CHARS = 8 * 1024 * 1024;
    private static final int MAX_RPC_METHOD_CHARS = 256;
    private static final int MAX_RPC_ID_CHARS = 256;

    private final AtomicBoolean closed = new AtomicBoolean();
    // A timed-out call may still receive a valid response after its caller has
    // given up. A bounded tombstone list distinguishes this from an unknown ID.
    private final Object retiredIdsLock = new Object();
    private final Deque<String> retiredIds = new ArrayDeque<>();
    private final Set<String> retiredIdSet = new HashSet<>();
    private static final int MAX_RETIRED_IDS = 1_024;
    private final Object stderrLock = new Object();
    private final Deque<String> stderrTail = new ArrayDeque<>();
    private int stderrTailChars;

    public JsonRpcConnection(Process process, JsonRpcListener listener) {
        this.process = Objects.requireNonNull(process, "process");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        startReaders();
        process.onExit().thenAccept(this::handleExit);
    }

    public CompletableFuture<Object> request(String method, Map<String, Object> params, Duration timeout) {
        requireRpcMethod(method);
        Objects.requireNonNull(timeout, "timeout");
        ensureOpen();
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        return requestWithOverloadRetry(method, params, timeout, deadlineNanos, 0);
    }

    private CompletableFuture<Object> requestWithOverloadRetry(
            String method, Map<String, Object> params, Duration originalTimeout,
            long deadlineNanos, int retryCount) {
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0L) {
            return CompletableFuture.failedFuture(
                    new TimeoutException(method + " timed out after " + originalTimeout));
        }
        Duration remaining = Duration.ofNanos(remainingNanos);
        return requestOnce(method, params, remaining).handle((value, error) -> {
            Throwable cause = unwrapCompletion(error);
            if (cause == null) {
                return CompletableFuture.completedFuture(value);
            }
            // -32001 means the App Server rejected a request, but it does not
            // prove a mutating operation was never accepted or partially run.
            // Retrying turn/start, steer, interrupt, logins or file operations
            // can duplicate externally visible effects. Only retry methods
            // that are explicitly known to be read-only.
            if (!isServerOverloaded(cause) || !isReadOnlyRequest(method)
                    || retryCount >= OVERLOAD_MAX_RETRIES) {
                return CompletableFuture.<Object>failedFuture(cause);
            }
            long delayMillis = overloadBackoffMillis(retryCount);
            if (System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMillis) >= deadlineNanos) {
                return CompletableFuture.<Object>failedFuture(
                        new TimeoutException(method + " timed out after " + originalTimeout));
            }
            CompletableFuture<Object> delayed = new CompletableFuture<>();
            pendingRetryWaits.add(delayed);
            delayed.whenComplete((ignored, retryError) -> pendingRetryWaits.remove(delayed));
            if (closed.get()) {
                delayed.completeExceptionally(new IOException("JSON-RPC connection is closed"));
                return delayed;
            }
            try {
                scheduler.schedule(() -> {
                    if (delayed.isDone()) {
                        return;
                    }
                    try {
                        requestWithOverloadRetry(
                                method, params, originalTimeout, deadlineNanos, retryCount + 1)
                                .whenComplete((retried, retryError) -> {
                                    if (retryError == null) {
                                        delayed.complete(retried);
                                    } else {
                                        delayed.completeExceptionally(unwrapCompletion(retryError));
                                    }
                                });
                    } catch (Throwable retryStartError) {
                        delayed.completeExceptionally(retryStartError);
                    }
                }, delayMillis, TimeUnit.MILLISECONDS);
            } catch (RuntimeException schedulingError) {
                delayed.completeExceptionally(schedulingError);
            }
            return delayed;
        }).thenCompose(future -> future);
    }

    private CompletableFuture<Object> requestOnce(
            String method, Map<String, Object> params, Duration timeout) {
        ensureOpen();
        if (!pendingSlots.tryAcquire()) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Too many pending JSON-RPC requests (limit " + MAX_PENDING_REQUESTS + ")"));
        }
        long id = nextId.getAndIncrement();
        String key = Long.toString(id);
        CompletableFuture<Object> result = new CompletableFuture<>();
        PendingRequest request = new PendingRequest(result);
        pending.put(key, request);

        LinkedHashMap<String, Object> message = new LinkedHashMap<>();
        message.put("method", method);
        message.put("id", id);
        message.put("params", params == null ? Map.of() : params);

        try {
            CompletableFuture<Void> writeFuture = send(message);
            request.setWriteFuture(writeFuture);
            writeFuture.whenComplete((ignored, error) -> {
                if (error != null && pending.remove(key, request)) {
                    retireId(key);
                    request.fail(unwrapCompletion(error));
                }
            });
            ScheduledFuture<?> timeoutTask = scheduler.schedule(() -> {
                if (pending.remove(key, request)) {
                    retireId(key);
                    // Do not let a request which has already timed out run from
                    // the outbound queue later. Once a write has started we
                    // cannot undo it, so the RPC still reports a timeout.
                    request.cancelUnsentWrite();
                    request.fail(new TimeoutException(method + " timed out after " + timeout));
                }
            }, Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
            request.setTimeoutTask(timeoutTask);
        } catch (RuntimeException error) {
            if (pending.remove(key, request)) {
                retireId(key);
                request.fail(error);
            }
        }
        return result;
    }

    /** Explicit allow-list: new and experimental methods must not inherit retries. */
    static boolean isReadOnlyRequest(String method) {
        return switch (method) {
            case "account/read", "account/rateLimits/read", "model/list",
                    "thread/list", "thread/read", "thread/turns/list", "thread/items/list",
                    "config/read", "skills/list", "plugin/list", "mcpServerStatus/list" -> true;
            default -> false;
        };
    }

    private static boolean isServerOverloaded(Throwable error) {
        return error instanceof JsonRpcException rpcError
                && JsonValues.longValueOrDefault(rpcError.error().get("code"), 0L) == -32001L;
    }

    private static long overloadBackoffMillis(int retryCount) {
        int shift = Math.max(0, Math.min(retryCount, 20));
        long exponential = Math.min(OVERLOAD_MAX_BACKOFF_MILLIS,
                OVERLOAD_INITIAL_BACKOFF_MILLIS << shift);
        long jitter = ThreadLocalRandom.current().nextLong(Math.max(1L, exponential / 2L + 1L));
        return Math.min(OVERLOAD_MAX_BACKOFF_MILLIS, exponential + jitter);
    }

    private static Throwable unwrapCompletion(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
                && (current instanceof java.util.concurrent.CompletionException
                        || current instanceof java.util.concurrent.ExecutionException)) {
            current = current.getCause();
        }
        return current;
    }

    public CompletableFuture<Void> notify(String method, Map<String, Object> params) {
        requireRpcMethod(method);
        LinkedHashMap<String, Object> message = new LinkedHashMap<>();
        message.put("method", method);
        if (params != null && !params.isEmpty()) {
            message.put("params", params);
        }
        return send(message);
    }

    private CompletableFuture<Void> send(Map<String, Object> message) {
        ensureOpen();
        int retainedChars = estimateRetainedChars(message, MAX_OUTBOUND_MESSAGE_CHARS);
        if (retainedChars > MAX_OUTBOUND_MESSAGE_CHARS) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "JSON-RPC message exceeds the outbound retention limit of "
                            + MAX_OUTBOUND_MESSAGE_CHARS + " characters"));
        }
        if (!writerRetainedChars.tryAcquire(retainedChars)) {
            IOException failure = new IOException(
                    "JSON-RPC writer retained-payload budget is saturated (limit "
                            + MAX_WRITER_RETAINED_CHARS + " characters)");
            closeDueTo(failure);
            return CompletableFuture.failedFuture(failure);
        }
        PendingWrite write = new PendingWrite(message, retainedChars);
        pendingWrites.add(write);
        try {
            writerExecutor.execute(write);
        } catch (RejectedExecutionException rejected) {
            IOException failure = new IOException(
                    "JSON-RPC writer queue is saturated (limit " + MAX_WRITER_QUEUE_SIZE + ")", rejected);
            write.reject(failure);
            closeDueTo(failure);
        }
        return write.future();
    }

    private void startReaders() {
        readerExecutor.execute(() -> readStdout(process));
        readerExecutor.execute(() -> readStderr(process));
    }

    private void readStdout(Process source) {
        try (PushbackReader reader = new PushbackReader(new BufferedReader(
                new InputStreamReader(source.getInputStream(), StandardCharsets.UTF_8)), 1)) {
            while (true) {
                String line;
                try {
                    line = readLimitedLine(reader, MAX_STDOUT_LINE_CHARS, "App Server stdout");
                } catch (LineTooLongException tooLong) {
                    if (!tooLong.resynchronized) {
                        throw tooLong;
                    }
                    // Only this one frame is lost; the stream is positioned at the
                    // next frame. Its pending request will fail by timeout.
                    listener.onProtocolError("<oversize stdout frame discarded>", tooLong);
                    continue;
                }
                if (line == null) {
                    break;
                }
                handleLine(line);
            }
            // EOF is terminal even if the child remains alive. Otherwise a
            // successfully acknowledged turn can remain RUNNING forever.
            // Allow a normally-exiting process a brief window to flush stderr,
            // so onExit retains the useful native exit code and diagnostic tail.
            if (!closed.get() && !process.waitFor(300, TimeUnit.MILLISECONDS)) {
                closeDueTo(new EOFException(
                        "Codex App Server stdout closed while its process was still running"));
            }
        } catch (Throwable error) {
            if (!closed.get()) {
                closeDueTo(error);
            }
        }
    }

    private void readStderr(Process source) {
        try (PushbackReader reader = new PushbackReader(new BufferedReader(
                new InputStreamReader(source.getErrorStream(), StandardCharsets.UTF_8)), 1)) {
            while (true) {
                String line;
                try {
                    line = readLimitedLine(reader, MAX_STDERR_LINE_CHARS, "App Server stderr");
                } catch (LineTooLongException tooLong) {
                    String diagnostic = "[stderr line omitted: " + tooLong.getMessage() + "]";
                    rememberStderr(diagnostic);
                    listener.onStderr(diagnostic);
                    continue;
                }
                if (line == null) {
                    return;
                }
                String safeLine = boundedText(line, MAX_PROTOCOL_DIAGNOSTIC_CHARS);
                rememberStderr(safeLine);
                listener.onStderr(safeLine);
            }
        } catch (IOException error) {
            if (!closed.get()) {
                listener.onProtocolError("<stderr>", error);
            }
        }
    }

    static String readLimitedLine(PushbackReader reader, int maxChars, String sourceName) throws IOException {
        return readLimitedLine(reader, maxChars, sourceName, MAX_OVERSIZE_DRAIN_CHARS);
    }

    static String readLimitedLine(PushbackReader reader, int maxChars, String sourceName, int drainBudget)
            throws IOException {
        Objects.requireNonNull(reader, "reader");
        int limit = Math.max(1, maxChars);
        String label = sourceName == null || sourceName.isBlank() ? "input" : sourceName;
        StringBuilder line = new StringBuilder(Math.min(limit, 8_192));
        boolean seen = false;
        while (true) {
            int next = reader.read();
            if (next < 0) {
                return seen ? line.toString() : null;
            }
            seen = true;
            char current = (char) next;
            if (current == '\n') {
                return line.toString();
            }
            if (current == '\r') {
                int following = reader.read();
                if (following >= 0 && following != '\n') {
                    reader.unread(following);
                }
                return line.toString();
            }
            if (line.length() >= limit) {
                // Discard the rest of the oversize line without storing it so the
                // next frame stays readable. If no terminator appears within the
                // drain budget, the stream is treated as unusable and the caller
                // closes the transport.
                boolean resynchronized = drainLine(reader, drainBudget);
                throw new LineTooLongException(label + " exceeded " + limit + " characters", resynchronized);
            }
            line.append(current);
        }
    }

    /** Returns true when a line terminator (or EOF) was reached within the budget. */
    private static boolean drainLine(PushbackReader reader, int budget) throws IOException {
        int remaining = Math.max(0, budget);
        while (remaining-- > 0) {
            int next = reader.read();
            if (next < 0 || next == '\n') {
                return true;
            }
            if (next == '\r') {
                int following = reader.read();
                if (following >= 0 && following != '\n') {
                    reader.unread(following);
                }
                return true;
            }
        }
        return false;
    }

    private void handleLine(String line) {
        try {
            Map<String, Object> message = MiniJson.parseObject(line);
            Object methodValue = message.get("method");
            Object id = message.get("id");
            String method = rpcMethod(methodValue);
            if (methodValue != null && method == null) {
                listener.onProtocolError(boundedText(line, MAX_PROTOCOL_DIAGNOSTIC_CHARS),
                        new IllegalArgumentException("Invalid JSON-RPC method"));
                return;
            }
            if (id != null && normalizeId(id) == null) {
                listener.onProtocolError(boundedText(line, MAX_PROTOCOL_DIAGNOSTIC_CHARS),
                        new IllegalArgumentException("Invalid JSON-RPC id"));
                return;
            }
            if (method != null && id != null) {
                handleServerRequest(id, method, JsonValues.object(message.get("params")));
            } else if (method != null) {
                listener.onNotification(method, JsonValues.object(message.get("params")));
            } else if (id != null) {
                handleResponse(id, message);
            } else {
                listener.onProtocolError(boundedText(line, MAX_PROTOCOL_DIAGNOSTIC_CHARS),
                        new IllegalArgumentException("Unknown JSON-RPC message"));
            }
        } catch (Throwable error) {
            listener.onProtocolError(boundedText(line, MAX_PROTOCOL_DIAGNOSTIC_CHARS), error);
        }
    }

    private void handleResponse(Object id, Map<String, Object> message) {
        String responseId = normalizeId(id);
        PendingRequest request = pending.remove(responseId);
        if (request == null) {
            if (consumeRetiredId(responseId)) {
                // The RPC timed out or failed before this late response arrived.
                // It is not a new protocol error and must never revive the call.
                return;
            }
            listener.onProtocolError("Unknown JSON-RPC response id: "
                    + boundedText(normalizeId(id), MAX_RPC_ID_CHARS),
                    new IllegalStateException("Response for unknown request id"));
            return;
        }
        // A JSON-RPC response must contain exactly one result or error field.
        // Missing result/error previously looked like a successful null response,
        // potentially allowing an invalid turn/start acknowledgement to proceed.
        boolean hasResult = message.containsKey("result");
        boolean hasError = message.containsKey("error");
        if (hasResult == hasError) {
            IOException malformed = new IOException(
                    "Invalid JSON-RPC response: exactly one of result or error is required");
            request.fail(malformed);
            listener.onProtocolError("Malformed JSON-RPC response envelope", malformed);
            return;
        }
        if (hasError) {
            Map<String, Object> error = JsonValues.object(message.get("error"));
            if (error.isEmpty()) {
                IOException malformed = new IOException("Invalid JSON-RPC response: missing error detail");
                request.fail(malformed);
                listener.onProtocolError("Malformed JSON-RPC response error", malformed);
            } else {
                request.fail(new JsonRpcException(error));
            }
        } else {
            request.complete(message.get("result"));
        }
    }

    private void retireId(String id) {
        if (id == null) return;
        synchronized (retiredIdsLock) {
            if (!retiredIdSet.add(id)) return;
            retiredIds.addLast(id);
            while (retiredIds.size() > MAX_RETIRED_IDS) {
                retiredIdSet.remove(retiredIds.removeFirst());
            }
        }
    }

    private boolean consumeRetiredId(String id) {
        if (id == null) return false;
        synchronized (retiredIdsLock) {
            if (!retiredIdSet.remove(id)) return false;
            retiredIds.remove(id);
            return true;
        }
    }

    private void handleServerRequest(Object id, String method, Map<String, Object> params) {
        ServerRequest request = new ServerRequest(id, method, params);
        CompletableFuture<Object> decision;
        try {
            decision = listener.onServerRequest(request);
            if (decision == null) {
                decision = CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }
        } catch (Throwable error) {
            decision = CompletableFuture.failedFuture(error);
        }
        decision.whenComplete((result, error) -> {
            LinkedHashMap<String, Object> response = new LinkedHashMap<>();
            response.put("id", id);
            if (error == null) {
                response.put("result", result == null ? Map.of() : result);
            } else {
                response.put("error", Map.of("code", -32000, "message", safeMessage(error)));
            }
            try {
                send(response).whenComplete((ignored, sendError) -> {
                    if (sendError != null) {
                        closeDueTo(unwrapCompletion(sendError));
                    }
                });
            } catch (RuntimeException sendError) {
                closeDueTo(sendError);
            }
        });
    }

    private static String safeMessage(Throwable error) {
        String message = error == null ? null : error.getMessage();
        String fallback = error == null ? "Unknown error" : error.getClass().getSimpleName();
        return boundedText(message == null || message.isBlank() ? fallback : message,
                MAX_ERROR_MESSAGE_CHARS);
    }

    private static String boundedText(String value, int limit) {
        String source = value == null ? "" : value;
        int safeLimit = Math.max(1, limit);
        StringBuilder output = new StringBuilder(Math.min(source.length(), safeLimit));
        for (int index = 0; index < source.length() && output.length() < safeLimit; index++) {
            char current = source.charAt(index);
            if ((current < 0x20 && current != '\n' && current != '\r' && current != '\t')
                    || current == 0x7f) {
                output.append(' ');
            } else {
                output.append(current);
            }
        }
        if (source.length() > safeLimit) {
            output.setCharAt(output.length() - 1, '…');
        }
        return output.toString();
    }

    private static String rpcMethod(Object value) {
        if (!(value instanceof String method)
                || method.isBlank()
                || method.length() > MAX_RPC_METHOD_CHARS
                || !method.equals(method.strip())) {
            return null;
        }
        return method;
    }

    private static void requireRpcMethod(String method) {
        if (rpcMethod(method) == null) {
            throw new IllegalArgumentException(
                    "JSON-RPC method must contain 1 to " + MAX_RPC_METHOD_CHARS + " characters");
        }
    }

    private static String normalizeId(Object id) {
        if (id instanceof BigDecimal number) {
            String normalized = number.stripTrailingZeros().toPlainString();
            return normalized.length() <= MAX_RPC_ID_CHARS ? normalized : null;
        }
        if (id instanceof String text) {
            return text.length() <= MAX_RPC_ID_CHARS ? text : null;
        }
        return null;
    }

    private static int estimateRetainedChars(Object value, int limit) {
        long[] total = { 0L };
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
        estimateRetainedChars(value, 0, Math.max(1, limit), total, seen);
        return total[0] > limit ? limit + 1 : Math.max(1, (int) total[0]);
    }

    private static void estimateRetainedChars(Object value, int depth, int limit, long[] total,
            IdentityHashMap<Object, Boolean> seen) {
        if (total[0] > limit) {
            return;
        }
        total[0] += 16L;
        if (value == null || value instanceof Boolean || value instanceof Number) {
            total[0] += 32L;
            return;
        }
        if (value instanceof CharSequence sequence) {
            total[0] += sequence.length();
            return;
        }
        if (depth >= 128 || seen.put(value, Boolean.TRUE) != null) {
            total[0] = (long) limit + 1L;
            return;
        }
        try {
            if (value instanceof Map<?, ?> map) {
                if (map.size() > 50_000) {
                    total[0] = (long) limit + 1L;
                    return;
                }
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        total[0] = (long) limit + 1L;
                        return;
                    }
                    total[0] += 32L + key.length();
                    estimateRetainedChars(entry.getValue(), depth + 1, limit, total, seen);
                    if (total[0] > limit) {
                        return;
                    }
                }
                return;
            }
            if (value instanceof Iterable<?> iterable) {
                int count = 0;
                for (Object entry : iterable) {
                    if (++count > 50_000) {
                        total[0] = (long) limit + 1L;
                        return;
                    }
                    estimateRetainedChars(entry, depth + 1, limit, total, seen);
                    if (total[0] > limit) {
                        return;
                    }
                }
                return;
            }
            if (value.getClass().isArray()) {
                int length = Array.getLength(value);
                if (length > 50_000) {
                    total[0] = (long) limit + 1L;
                    return;
                }
                for (int index = 0; index < length; index++) {
                    estimateRetainedChars(Array.get(value, index), depth + 1, limit, total, seen);
                    if (total[0] > limit) {
                        return;
                    }
                }
                return;
            }
            total[0] = (long) limit + 1L;
        } finally {
            seen.remove(value);
        }
    }

    private void handleExit(Process exited) {
        int exitCode = exited.exitValue();
        if (closed.compareAndSet(false, true)) {
            IOException failure = new IOException(exitFailureMessage(exitCode));
            notifyClosedSafely(exitCode, failure);
            failPending(failure);
            shutdownExecutors();
        }
    }

    private void rememberStderr(String line) {
        String value = line == null ? "" : line.stripTrailing();
        if (value.isEmpty()) {
            return;
        }
        synchronized (stderrLock) {
            stderrTail.addLast(value);
            stderrTailChars += value.length() + 1;
            while (stderrTail.size() > STDERR_TAIL_MAX_LINES
                    || stderrTailChars > STDERR_TAIL_MAX_CHARS) {
                String removed = stderrTail.removeFirst();
                stderrTailChars -= removed.length() + 1;
            }
        }
    }

    private String exitFailureMessage(int exitCode) {
        String tail;
        synchronized (stderrLock) {
            tail = String.join(System.lineSeparator(), stderrTail);
        }
        if (tail.isBlank()) {
            return "App Server exited with code " + exitCode
                    + ". No stderr output was captured.";
        }
        return "App Server exited with code " + exitCode
                + System.lineSeparator()
                + "App Server stderr:"
                + System.lineSeparator()
                + tail;
    }

    private void closeDueTo(Throwable error) {
        if (closed.compareAndSet(false, true)) {
            notifyClosedSafely(safeExitValue(), error);
            failPending(error);
            terminateChild();
            shutdownExecutors();
        }
    }

    private void notifyClosedSafely(int exitCode, Throwable failure) {
        try {
            listener.onClosed(exitCode, failure);
        } catch (Throwable callbackError) {
            // User-interface callbacks must not prevent releasing blocked RPC
            // calls or terminating a native process after a transport failure.
            if (failure != null && callbackError != failure) {
                failure.addSuppressed(callbackError);
            }
        }
    }

    private int safeExitValue() {
        try {
            return process.exitValue();
        } catch (IllegalThreadStateException running) {
            return -1;
        }
    }

    private void failPending(Throwable error) {
        pending.forEach((id, request) -> {
            if (pending.remove(id, request)) {
                request.fail(error);
            }
        });
        for (CompletableFuture<Object> retry : java.util.List.copyOf(pendingRetryWaits)) {
            retry.completeExceptionally(error == null
                    ? new IOException("JSON-RPC retry was cancelled")
                    : error);
        }
        pendingRetryWaits.clear();
    }

    int pendingRequestCount() {
        return pending.size();
    }

    private final class PendingWrite implements Runnable {
        private final Map<String, Object> message;
        private final int retainedChars;
        private final AtomicBoolean waitingToStart = new AtomicBoolean(true);
        private final AtomicBoolean finished = new AtomicBoolean();
        private final CompletableFuture<Void> future = new CompletableFuture<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                // Cancellation is only safe while the message is still queued.
                // Do not signal that an already-started write was unsent.
                if (!waitingToStart.compareAndSet(true, false)) {
                    return false;
                }
                boolean cancelled = super.cancel(mayInterruptIfRunning);
                finish();
                // Remove the stale envelope immediately; otherwise the bounded
                // executor queue retains its potentially large payload until
                // the blocked writer can start the next task.
                writerExecutor.remove(PendingWrite.this);
                return cancelled;
            }
        };

        private PendingWrite(Map<String, Object> message, int retainedChars) {
            this.message = message;
            this.retainedChars = retainedChars;
        }

        private CompletableFuture<Void> future() {
            return future;
        }

        private void reject(Throwable error) {
            if (finish()) {
                future.completeExceptionally(error == null
                        ? new IOException("JSON-RPC write was cancelled")
                        : error);
            }
        }

        @Override
        public void run() {
            if (!waitingToStart.compareAndSet(true, false)) {
                // Expired while waiting in the writer executor's queue.
                finish();
                return;
            }
            if (future.isDone()) {
                finish();
                return;
            }
            try {
                writer.write(MiniJson.stringify(message));
                writer.newLine();
                writer.flush();
                if (finish()) {
                    future.complete(null);
                }
            } catch (Throwable error) {
                if (finish()) {
                    future.completeExceptionally(error);
                }
                closeDueTo(error);
            }
        }

        private boolean finish() {
            if (!finished.compareAndSet(false, true)) {
                return false;
            }
            pendingWrites.remove(this);
            writerRetainedChars.release(retainedChars);
            return true;
        }
    }

    private final class PendingRequest {
        private final CompletableFuture<Object> future;
        private final AtomicBoolean finished = new AtomicBoolean();
        private volatile ScheduledFuture<?> timeoutTask;
        private volatile CompletableFuture<Void> writeFuture;

        private PendingRequest(CompletableFuture<Object> future) {
            this.future = future;
        }

        private void setWriteFuture(CompletableFuture<Void> write) {
            this.writeFuture = write;
        }

        private void cancelUnsentWrite() {
            CompletableFuture<Void> write = writeFuture;
            if (write != null) {
                write.cancel(false);
            }
        }

        private void setTimeoutTask(ScheduledFuture<?> task) {
            timeoutTask = task;
            if (finished.get() && task != null) {
                task.cancel(false);
            }
        }

        private void complete(Object value) {
            if (finish()) {
                future.complete(value);
            }
        }

        private void fail(Throwable error) {
            if (finish()) {
                future.completeExceptionally(error == null
                        ? new IOException("JSON-RPC request failed")
                        : error);
            }
        }

        private boolean finish() {
            if (!finished.compareAndSet(false, true)) {
                return false;
            }
            ScheduledFuture<?> task = timeoutTask;
            if (task != null) {
                task.cancel(false);
            }
            pendingSlots.release();
            return true;
        }
    }

    private static final class LineTooLongException extends IOException {
        private static final long serialVersionUID = 1L;
        /** True when the oversize line was fully discarded and the stream is positioned at the next line. */
        private final boolean resynchronized;

        private LineTooLongException(String message, boolean resynchronized) {
            super(message);
            this.resynchronized = resynchronized;
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("JSON-RPC connection is closed");
        }
    }

    /**
     * Never rely on graceful termination alone. A child may ignore the
     * termination request while holding an output pipe open. Escalate off the
     * caller/JSON-RPC reader thread so closing a View cannot block SWT.
     */
    private void terminateChild() {
        process.destroy();
        CompletableFuture.delayedExecutor(2L, TimeUnit.SECONDS).execute(() -> {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        });
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        failPending(new IOException("JSON-RPC connection closed"));
        terminateChild();
        shutdownExecutors();
        // Do not synchronously close BufferedWriter: another thread may hold
        // its lock while blocked in a native pipe write. Process destruction
        // releases the pipe, and the forced-termination watchdog bounds leaks.
    }

    private void shutdownExecutors() {
        IOException failure = new IOException("JSON-RPC connection stopped before queued write completed");
        for (PendingWrite write : java.util.List.copyOf(pendingWrites)) {
            write.reject(failure);
        }
        for (Runnable task : writerExecutor.shutdownNow()) {
            if (task instanceof PendingWrite write) {
                write.reject(failure);
            }
        }
        pendingWrites.clear();
        readerExecutor.shutdownNow();
        scheduler.shutdownNow();
    }
}
