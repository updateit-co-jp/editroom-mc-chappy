package jp.updateit.editroom.mcchappy.ui;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/**
 * Delivers App Server notifications in order without running UI-side parsing on the
 * JSON-RPC reader thread. High-frequency delta notifications are coalesced and the
 * queue is bounded so a stalled UI cannot create an unbounded memory backlog.
 */
final class NotificationDispatcher implements AutoCloseable {
    private static final int MAX_QUEUE_SIZE = 64;
    private static final int DELTA_HEAD_CHARS = 2_000;
    private static final int DELTA_TAIL_CHARS = 4_000;
    private static final int MAX_PAYLOAD_DEPTH = 16;
    private static final int MAX_COLLECTION_ENTRIES = 256;
    private static final int MAX_SINGLE_STRING_CHARS = 256_000;
    private static final int MAX_PAYLOAD_STRING_CHARS = 512_000;
    private static final int MAX_FILE_METADATA_PATHS = 4096;
    private static final int MAX_HEADER_CHARS = 65_536;
    private static final java.util.regex.Pattern HUNK = java.util.regex.Pattern.compile(
            "^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*$");

    @FunctionalInterface
    interface Handler {
        void handle(Object sourceToken, String method, Map<String, Object> params);
    }

    private final Object monitor = new Object();
    private final ArrayDeque<Notification> queue = new ArrayDeque<>();
    private final Handler handler;
    private final Consumer<Throwable> errorHandler;
    private final Thread worker;
    private boolean closed;
    private boolean handling;
    private Runnable afterQueuedNotifications;
    private long droppedDeltaNotifications;

    NotificationDispatcher(Handler handler, Consumer<Throwable> errorHandler) {
        this.handler = Objects.requireNonNull(handler, "handler");
        this.errorHandler = errorHandler == null ? ignored -> { } : errorHandler;
        worker = new Thread(this::runLoop, "Codex UI notification dispatcher");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * @return false when a structural event could not be queued. Callers MUST
     *         terminate the affected transport rather than silently lose state.
     *         Dropped high-frequency deltas are considered accepted.
     */
    boolean submit(Object sourceToken, String method, Map<String, Object> params) {
        return enqueue(Notification.create(sourceToken, method, params));
    }

    boolean submitControl(Runnable controlTask) {
        return controlTask != null && enqueue(Notification.control(controlTask, false));
    }

    /** Fatal transport shutdown and error callbacks must survive a saturated event queue. */
    boolean submitCriticalControl(Runnable controlTask) {
        return controlTask != null && enqueue(Notification.control(controlTask, true));
    }

    /**
     * One reserved terminal slot, outside the 64-event queue. A transport EOF
     * must drain already admitted notifications even when the normal queue is
     * full. A newer connection's terminal replaces a superseded connection's
     * callback; the owner still checks the connection token before acting.
     */
    boolean submitAfterQueuedNotifications(Runnable controlTask) {
        if (controlTask == null) return false;
        synchronized (monitor) {
            if (closed) return false;
            afterQueuedNotifications = controlTask;
            monitor.notifyAll();
            return true;
        }
    }

    private boolean enqueue(Notification incoming) {
        synchronized (monitor) {
            if (closed) {
                return false;
            }
            Notification last = queue.peekLast();
            if (last != null && last.merge(incoming)) {
                monitor.notifyAll();
                return true;
            }
            if (queue.size() >= MAX_QUEUE_SIZE) {
                if (incoming.delta != null) {
                    droppedDeltaNotifications++;
                    return true;
                }
                // Never silently displace any non-delta notification, even
                // when a new event has greater priority. A missing item/started
                // or approval event can invalidate later replay. When the
                // queue consists entirely of structural events, report the
                // overflow so the owning transport fails closed.
                removeOldestDelta();
                if (queue.size() >= MAX_QUEUE_SIZE) {
                    return false;
                }
            }
            incoming.releaseMergeFragment();
            queue.addLast(incoming);
            monitor.notifyAll();
            return true;
        }
    }

    long droppedDeltaNotifications() {
        synchronized (monitor) {
            return droppedDeltaNotifications;
        }
    }

    int queuedNotifications() {
        synchronized (monitor) {
            return queue.size() + (handling ? 1 : 0) + (afterQueuedNotifications == null ? 0 : 1);
        }
    }

    boolean awaitIdle(Duration timeout) throws InterruptedException {
        long remainingNanos = Math.max(0L, timeout == null ? 0L : timeout.toNanos());
        long deadline = System.nanoTime() + remainingNanos;
        synchronized (monitor) {
            while ((!queue.isEmpty() || handling || afterQueuedNotifications != null) && remainingNanos > 0L) {
                long millis = Math.max(1L, remainingNanos / 1_000_000L);
                monitor.wait(millis);
                remainingNanos = deadline - System.nanoTime();
            }
            return queue.isEmpty() && !handling && afterQueuedNotifications == null;
        }
    }

    private void removeOldestDelta() {
        Iterator<Notification> iterator = queue.iterator();
        while (iterator.hasNext()) {
            Notification notification = iterator.next();
            if (notification.delta != null) {
                iterator.remove();
                droppedDeltaNotifications++;
                return;
            }
        }
    }

    private void runLoop() {
        while (true) {
            Notification notification;
            synchronized (monitor) {
                while (queue.isEmpty() && afterQueuedNotifications == null && !closed) {
                    try {
                        monitor.wait();
                    } catch (InterruptedException interrupted) {
                        if (closed) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
                if (closed && queue.isEmpty() && afterQueuedNotifications == null) {
                    return;
                }
                if (queue.isEmpty()) {
                    notification = Notification.control(afterQueuedNotifications, true);
                    afterQueuedNotifications = null;
                } else notification = queue.removeFirst();
                handling = true;
            }
            try {
                notification.dispatch(handler);
            } catch (Throwable error) {
                try {
                    errorHandler.accept(error);
                } catch (Throwable ignored) {
                    // Keep the dispatcher alive even if diagnostics fail.
                }
            } finally {
                synchronized (monitor) {
                    handling = false;
                    monitor.notifyAll();
                }
            }
        }
    }

    @Override
    public void close() {
        synchronized (monitor) {
            if (closed) {
                return;
            }
            closed = true;
            queue.clear();
            afterQueuedNotifications = null;
            monitor.notifyAll();
        }
        worker.interrupt();
    }

    private static final class Notification {
        private final Object sourceToken;
        private final String method;
        private final Map<String, Object> baseParams;
        private final String mergeKey;
        private final BoundedDelta delta;
        private String mergeFragment;
        private final Runnable controlTask;
        private final boolean protectedControl;
        private final int priority;

        private Notification(Object sourceToken, String method, Map<String, Object> baseParams,
                String mergeKey, BoundedDelta delta, String mergeFragment,
                Runnable controlTask, boolean protectedControl, int priority) {
            this.sourceToken = sourceToken;
            this.method = method;
            this.baseParams = baseParams;
            this.mergeKey = mergeKey;
            this.delta = delta;
            this.mergeFragment = mergeFragment;
            this.controlTask = controlTask;
            this.protectedControl = protectedControl;
            this.priority = priority;
        }

        private static Notification create(Object sourceToken, String method, Map<String, Object> params) {
            String safeMethod = method == null ? "" : method;
            LinkedHashMap<String, Object> copied = boundedParams(params);
            if ("turn/diff/updated".equals(safeMethod) && params != null
                    && params.get("diff") instanceof String original && copied.get("diff") == null) {
                FileMetadata metadata = aggregateMetadata(original);
                copied.put("_codexFileChanges", metadata.files());
                copied.put("_codexFileChangesComplete", metadata.complete());
            }
            String deltaText = coalescibleDelta(safeMethod, copied.get("delta"));
            if (deltaText == null) {
                return new Notification(sourceToken, safeMethod,
                        Collections.unmodifiableMap(copied), null, null, null,
                        null, isCritical(safeMethod), priority(safeMethod));
            }
            copied.remove("delta");
            String key = safeMethod + '\u0000'
                    + scalar(copied.get("threadId")) + '\u0000'
                    + scalar(copied.get("turnId")) + '\u0000'
                    + itemId(copied) + '\u0000'
                    + scalar(copied.get("summaryIndex")) + '\u0000'
                    + scalar(copied.get("contentIndex"));
            BoundedDelta bounded = new BoundedDelta(DELTA_HEAD_CHARS, DELTA_TAIL_CHARS);
            bounded.append(deltaText);
            return new Notification(sourceToken, safeMethod,
                    Collections.unmodifiableMap(copied), key, bounded, deltaText,
                    null, false, 0);
        }


        private static LinkedHashMap<String, Object> boundedParams(Map<String, Object> params) {
            LinkedHashMap<String, Object> copied = new LinkedHashMap<>();
            if (params == null || params.isEmpty()) {
                return copied;
            }
            PayloadBudget budget = new PayloadBudget(MAX_PAYLOAD_STRING_CHARS);
            int count = 0;
            for (Map.Entry<String, Object> entry : params.entrySet()) {
                // These fields are generated only from the original aggregate,
                // never accepted as metadata supplied by the remote peer.
                if ("_codexFileChanges".equals(entry.getKey()) || "_codexFileChangesComplete".equals(entry.getKey())) continue;
                if (count++ >= MAX_COLLECTION_ENTRIES) {
                    copied.put("_truncated", true);
                    break;
                }
                String key = boundedIdentity(entry.getKey(), 512);
                copied.put(key, boundedField(key, entry.getValue(), 0, budget));
            }
            return copied;
        }

        private static Object boundedValue(Object value, int depth, PayloadBudget budget) {
            if (value == null || value instanceof Boolean || value instanceof Number) {
                return value;
            }
            if (value instanceof String text) {
                return boundedString(text, MAX_SINGLE_STRING_CHARS, budget);
            }
            if (depth >= MAX_PAYLOAD_DEPTH) {
                return "[nested value omitted]";
            }
            if (value instanceof Map<?, ?> map) {
                LinkedHashMap<String, Object> result = new LinkedHashMap<>();
                int count = 0;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (count++ >= MAX_COLLECTION_ENTRIES) {
                        result.put("_truncated", true);
                        break;
                    }
                    String key = boundedIdentity(String.valueOf(entry.getKey()), 512);
                    result.put(key, boundedField(key, entry.getValue(), depth + 1, budget));
                }
                return Collections.unmodifiableMap(result);
            }
            if (value instanceof Iterable<?> iterable) {
                java.util.ArrayList<Object> result = new java.util.ArrayList<>();
                int count = 0;
                for (Object element : iterable) {
                    if (count++ >= MAX_COLLECTION_ENTRIES) {
                        result.add("[additional entries omitted]");
                        break;
                    }
                    result.add(boundedValue(element, depth + 1, budget));
                }
                return Collections.unmodifiableList(result);
            }
            return boundedString(String.valueOf(value), MAX_SINGLE_STRING_CHARS, budget);
        }

        private static Object boundedField(String key, Object value, int depth, PayloadBudget budget) {
            if ("diff".equals(key) && value instanceof String text) {
                // A patch or added/deleted-file body is evidence, never a text
                // preview. A truncated string can still parse as a valid hunk
                // or whole file, permanently poisoning recorded comparisons.
                if (text.length() > MAX_SINGLE_STRING_CHARS || text.length() > budget.remaining()) return null;
                budget.consume(text.length());
                return text;
            }
            if (value instanceof String text && switch (key) {
                case "id", "type", "phase", "status", "threadId", "turnId", "itemId",
                        "path", "cwd", "move_path", "movePath", "grantRoot" -> true;
                default -> false;
            }) {
                // Long display text must not consume the routing/path budget.
                // Reject an invalid oversized identity instead of inventing a
                // different filename or opaque ID by appending an ellipsis.
                return text.length() <= 4096 ? text : null;
            }
            return boundedValue(value, depth, budget);
        }

        private static String boundedIdentity(String value, int limit) {
            String key = value == null ? "" : value;
            return key.length() <= limit ? key : key.substring(0, limit);
        }

        private record FileMetadata(java.util.List<Map<String, Object>> files, boolean complete) { }

        /** Read bounded headers without copying huge hunk bodies or splitting the whole diff. */
        private static FileMetadata aggregateMetadata(String diff) {
            java.util.ArrayList<Map<String, Object>> files = new java.util.ArrayList<>();
            StringBuilder headers = new StringBuilder();
            int[] remaining = { MAX_PAYLOAD_STRING_CHARS };
            long oldRemaining = 0, newRemaining = 0;
            boolean oldHeader = false, newHeader = false, complete = true;
            java.util.regex.Matcher hunk = HUNK.matcher(diff);
            for (int start = 0; start < diff.length();) {
                int newline = diff.indexOf('\n', start);
                int end = newline < 0 ? diff.length() : newline;
                if (end > start && diff.charAt(end - 1) == '\r') end--;
                boolean gitHeader = starts(diff, start, end, "diff --git ");
                boolean plainBoundary = oldRemaining == 0 && newRemaining == 0 && oldHeader && newHeader
                        && starts(diff, start, end, "--- ");
                if (gitHeader || plainBoundary) {
                    if (!appendMetadata(headers, files, remaining)) return new FileMetadata(java.util.List.copyOf(files), false);
                    headers.setLength(0);
                    oldHeader = false; newHeader = false;
                    oldRemaining = 0; newRemaining = 0;
                }
                if (oldRemaining == 0 && newRemaining == 0) {
                    boolean old = starts(diff, start, end, "--- ");
                    boolean next = starts(diff, start, end, "+++ ");
                    if (old) oldHeader = true;
                    if (next) newHeader = true;
                    if (gitHeader || old || next || starts(diff, start, end, "new file mode ")
                            || starts(diff, start, end, "deleted file mode ")
                            || starts(diff, start, end, "rename from ") || starts(diff, start, end, "rename to ")) {
                        if (headers.length() + end - start + 1 <= MAX_HEADER_CHARS) {
                            headers.append(diff, start, end).append('\n');
                        } else complete = false;
                    }
                }
                if (starts(diff, start, end, "@@ ")) {
                    if (hunk.region(start, end).matches()) {
                        try {
                            oldRemaining = hunk.group(2) == null ? 1 : Long.parseLong(hunk.group(2));
                            newRemaining = hunk.group(4) == null ? 1 : Long.parseLong(hunk.group(4));
                        } catch (NumberFormatException malformed) {
                            oldRemaining = Long.MAX_VALUE; newRemaining = Long.MAX_VALUE; complete = false;
                        }
                    } else {
                        oldRemaining = Long.MAX_VALUE; newRemaining = Long.MAX_VALUE; complete = false;
                    }
                } else if (end > start && (oldRemaining > 0 || newRemaining > 0)) {
                    char marker = diff.charAt(start);
                    if (marker == ' ' || marker == '-') oldRemaining = Math.max(0, oldRemaining - 1);
                    if (marker == ' ' || marker == '+') newRemaining = Math.max(0, newRemaining - 1);
                }
                start = newline < 0 ? diff.length() : newline + 1;
            }
            complete &= appendMetadata(headers, files, remaining);
            if (files.isEmpty() && !diff.isBlank()) complete = false;
            return new FileMetadata(java.util.List.copyOf(files), complete);
        }

        private static boolean appendMetadata(StringBuilder headers,
                java.util.List<Map<String, Object>> files, int[] remaining) {
            // Reuse the authoritative parser for Git quoting, rename pairs,
            // /dev/null and plain unified headers. Only small headers reach it.
            for (TurnFileChanges.Patch patch : TurnFileChanges.splitDiff(headers.toString())) {
                int weight = patch.path().length() + patch.kind().length();
                if (files.size() >= MAX_FILE_METADATA_PATHS || patch.path().length() > 4096 || weight > remaining[0]) return false;
                remaining[0] -= weight;
                files.add(Map.of("path", patch.path(), "kind", patch.kind()));
            }
            return true;
        }

        private static boolean starts(String text, int start, int end, String prefix) {
            return end - start >= prefix.length() && text.regionMatches(start, prefix, 0, prefix.length());
        }

        private static String boundedString(String value, int perValueLimit, PayloadBudget budget) {
            String source = value == null ? "" : value;
            int allowance = Math.min(Math.max(0, perValueLimit), budget.remaining());
            if (allowance <= 0) {
                return "[payload text omitted]";
            }
            int used = Math.min(source.length(), allowance);
            budget.consume(used);
            if (used == source.length()) {
                return source;
            }
            if (used == 0) {
                return "[payload text omitted]";
            }
            return source.substring(0, Math.max(0, used - 1)) + "…";
        }

        private static final class PayloadBudget {
            private int remaining;

            private PayloadBudget(int limit) {
                remaining = Math.max(0, limit);
            }

            private int remaining() {
                return remaining;
            }

            private void consume(int amount) {
                remaining = Math.max(0, remaining - Math.max(0, amount));
            }
        }

        private static Notification control(Runnable task, boolean fatal) {
            return new Notification(null, "", Map.of(), null, null, null,
                    task, true, fatal ? 6 : 3);
        }

        private static int priority(String method) {
            return switch (method) {
                case "item/started" -> 1;
                case "item/completed" -> 2;
                case "turn/started" -> 3;
                case "error", "serverRequest/resolved" -> 4;
                case "turn/completed" -> 5;
                default -> 0;
            };
        }

        private boolean merge(Notification other) {
            if (controlTask != null || delta == null || other == null || other.delta == null
                    || sourceToken != other.sourceToken
                    || !mergeKey.equals(other.mergeKey)
                    || !baseParams.equals(other.baseParams)) {
                return false;
            }
            delta.append(other.mergeFragment == null ? other.delta.value() : other.mergeFragment);
            return true;
        }

        private void releaseMergeFragment() {
            mergeFragment = null;
        }

        private void dispatch(Handler handler) {
            if (controlTask != null) {
                controlTask.run();
                return;
            }
            handler.handle(sourceToken, method, params());
        }

        private Map<String, Object> params() {
            if (delta == null) {
                return baseParams;
            }
            LinkedHashMap<String, Object> delivered = new LinkedHashMap<>(baseParams);
            delivered.put("delta", delta.value());
            return Collections.unmodifiableMap(delivered);
        }

        private static boolean isCritical(String method) {
            return "turn/started".equals(method)
                    || "turn/completed".equals(method)
                    || "item/started".equals(method)
                    || "item/completed".equals(method)
                    || "serverRequest/resolved".equals(method)
                    || "error".equals(method);
        }

        private static String coalescibleDelta(String method, Object rawDelta) {
            if (!(method.endsWith("/delta")
                    || method.endsWith("/outputDelta")
                    || method.endsWith("/summaryTextDelta")
                    || method.endsWith("/textDelta"))) {
                return null;
            }
            if (rawDelta instanceof String text) {
                return text;
            }
            // Only strings are a safe stream-merge target. Structured delta
            // objects must preserve their original JSON shape so the event
            // handler can interpret their type and metadata correctly.
            return null;
        }

        private static String itemId(Map<String, Object> params) {
            Object direct = params.get("itemId");
            if (direct != null) {
                return scalar(direct);
            }
            Object item = params.get("item");
            if (item instanceof Map<?, ?> map) {
                return scalar(map.get("id"));
            }
            return "";
        }

        private static String scalar(Object value) {
            return value == null ? "" : String.valueOf(value);
        }
    }

    private static final class BoundedDelta {
        private final BoundedTextAccumulator text;

        private BoundedDelta(int headLimit, int tailLimit) {
            text = new BoundedTextAccumulator(headLimit, tailLimit);
        }

        private void append(String value) {
            text.append(value);
        }

        private String value() {
            long omitted = text.omittedLength();
            String marker = omitted <= 0L
                    ? ""
                    : "\n\n... " + omitted + " characters omitted ...\n\n";
            return text.value(marker);
        }
    }
}
