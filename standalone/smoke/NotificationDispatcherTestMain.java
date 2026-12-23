package jp.updateit.editroom.mcchappy.ui;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class NotificationDispatcherTestMain {
    private NotificationDispatcherTestMain() {
    }

    public static void main(String[] args) throws Exception {
        CountDownLatch handlerEntered = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        List<String> delivered = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            handlerEntered.countDown();
            try {
                releaseHandler.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            delivered.add(method + ":" + String.valueOf(params.get("itemId")));
        }, error -> {
            throw new AssertionError("Notification handler failed", error);
        });
        try {
            Object token = new Object();
            dispatcher.submit(token, "item/agentMessage/delta",
                    Map.of("itemId", "answer", "delta", "a"));
            require(handlerEntered.await(2, TimeUnit.SECONDS), "Dispatcher worker did not start");

            long started = System.nanoTime();
            for (int index = 0; index < 20_000; index++) {
                dispatcher.submit(token, "item/agentMessage/delta",
                        Map.of("itemId", "answer", "delta", "x"));
            }
            long enqueueMillis = (System.nanoTime() - started) / 1_000_000L;
            require(enqueueMillis < 1_000L,
                    "Notification submission must not wait for the slow consumer: " + enqueueMillis + " ms");
            require(dispatcher.queuedNotifications() <= 3,
                    "Adjacent deltas must be coalesced rather than queued individually");

            for (int index = 0; index < 1_000; index++) {
                dispatcher.submit(token, "item/reasoning/delta",
                        Map.of("itemId", "reasoning-" + index, "delta", "detail"));
            }
            require(dispatcher.queuedNotifications() <= 65,
                    "Notification backlog must remain bounded");
            require(dispatcher.droppedDeltaNotifications() > 0,
                    "Excess delta traffic must be shed instead of consuming unbounded memory");
            dispatcher.submit(token, "turn/completed", Map.of("threadId", "thread-1"));
            dispatcher.submit(token, "serverRequest/resolved",
                    Map.of("threadId", "thread-1", "requestId", 77));
            dispatcher.submit(token, "item/started", Map.of("itemId", "approval-item"));
            require(dispatcher.submitControl(() -> delivered.add("control-event")),
                    "Control dispatch must be accepted while the dispatcher is active");
            require(dispatcher.queuedNotifications() <= 65,
                    "Control dispatch must preserve the fixed notification queue bound");

            releaseHandler.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Dispatcher did not drain");
            require(delivered.stream().anyMatch(value -> value.startsWith("turn/completed:")),
                    "Control notifications must survive delta backpressure");
            require(delivered.stream().anyMatch(value -> value.startsWith("serverRequest/resolved:")),
                    "Resolved server requests must survive delta backpressure");
            int startedIndex = delivered.indexOf("item/started:approval-item");
            int controlIndex = delivered.indexOf("control-event");
            require(startedIndex >= 0 && controlIndex > startedIndex,
                    "Control events must remain ordered after preceding notifications");
            System.out.println("ORDERED BOUNDED NOTIFICATION DISPATCH TEST PASSED");
        } finally {
            releaseHandler.countDown();
            dispatcher.close();
        }

        verifyProtectedQueueRemainsBounded();
        verifyTerminalEventSurvivesProtectedFlood();
        verifyCriticalControlSurvivesProtectedFlood();
        verifyPayloadIsBounded();
        verifyTerminalOverflowIsReported();
        verifyDeltaCoalescingPreservesTurnIds();
        verifyStructuredDeltasRemainDistinct();
        verifyContentIndexPreventsCrossSegmentMerge();
        verifyOtherMetadataPreventsMerge();
    }

    private static void verifyProtectedQueueRemainsBounded() throws Exception {
        CountDownLatch handlerEntered = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            handlerEntered.countDown();
            try {
                releaseHandler.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, error -> {
            throw new AssertionError("Notification handler failed", error);
        });
        try {
            dispatcher.submit(new Object(), "item/started", Map.of("itemId", "block"));
            require(handlerEntered.await(2, TimeUnit.SECONDS), "Dispatcher worker did not block");
            for (int index = 0; index < 64; index++) {
                require(dispatcher.submitControl(() -> { }),
                        "Protected control should fit inside the fixed queue");
            }
            require(!dispatcher.submitControl(() -> { }),
                    "Protected controls must fail fast instead of growing the queue without bound");
            require(dispatcher.queuedNotifications() <= 65,
                    "The dispatcher queue and active handler must stay fully bounded");
        } finally {
            releaseHandler.countDown();
            dispatcher.close();
        }
    }


    private static void verifyTerminalEventSurvivesProtectedFlood() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            received.add(method + ":" + params.get("itemId"));
        }, error -> { throw new AssertionError(error); });
        try {
            Object token = new Object();
            require(dispatcher.submit(token, "item/started", Map.of("itemId", "block")),
                    "Blocking structural event was rejected");
            require(entered.await(2, TimeUnit.SECONDS), "Notification worker did not block");
            for (int i = 0; i < 64; i++) {
                require(dispatcher.submit(token, "item/started", Map.of("itemId", "tool-" + i)),
                        "A structural event was rejected before the queue was full");
            }
            require(!dispatcher.submit(token, "turn/completed", Map.of("threadId", "thread-1",
                    "turn", Map.of("id", "turn-1", "status", "completed"))),
                    "A terminal event MUST report overflow rather than silently replace item/started");
            require(dispatcher.queuedNotifications() <= 65, "Protected saturation breached bound");
            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Saturated queue did not drain");
            require(received.contains("item/started:tool-0")
                    && received.contains("item/started:tool-63"),
                    "An accepted structural event was silently evicted by a later terminal event");
            require(received.size() == 65, "Unexpected notification duplication/loss");
        } finally {
            release.countDown();
            dispatcher.close();
        }
    }

    private static void verifyCriticalControlSurvivesProtectedFlood() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            received.add(method);
        }, error -> { throw new AssertionError(error); });
        try {
            dispatcher.submit(new Object(), "item/started", Map.of("itemId", "block"));
            require(entered.await(2, TimeUnit.SECONDS), "Notification worker did not block");
            for (int i = 0; i < 64; i++) {
                require(dispatcher.submitControl(() -> received.add("status")),
                        "Protected control was rejected before the queue was full");
            }
            Runnable disconnected = () -> received.add("disconnected");
            if (!dispatcher.submitCriticalControl(disconnected)) {
                // Matches CodexUiService.submitTerminalTransportStatus: critical
                // shutdown callbacks run directly when the queue is saturated.
                disconnected.run();
            }
            require(dispatcher.queuedNotifications() <= 65, "Critical callback breached queue bound");
            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Fatal callback fallback did not finish");
            require(Collections.frequency(received, "disconnected") == 1,
                    "Fatal callback must run exactly once even when the queue is full");
            require(Collections.frequency(received, "status") == 64,
                    "Accepted control notifications must not be evicted");
        } finally {
            release.countDown();
            dispatcher.close();
        }
    }

    private static void verifyPayloadIsBounded() throws Exception {
        CountDownLatch delivered = new CountDownLatch(1);
        List<Map<String, Object>> received = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            received.add(params);
            delivered.countDown();
        }, error -> {
            throw new AssertionError("Notification handler failed", error);
        });
        try {
            String huge = "x".repeat(400_000);
            ArrayList<Object> entries = new ArrayList<>();
            for (int index = 0; index < 400; index++) {
                entries.add(Map.of("value", huge));
            }
            dispatcher.submit(new Object(), "item/completed",
                    Map.of("text", huge, "entries", entries));
            require(delivered.await(5, TimeUnit.SECONDS), "Bounded payload was not delivered");
            Map<String, Object> params = received.get(0);
            require(String.valueOf(params.get("text")).length() <= 256_000,
                    "Single notification string exceeded its bound");
            Object values = params.get("entries");
            require(values instanceof List<?> list && list.size() <= 257,
                    "Notification collection exceeded its bound");
        } finally {
            dispatcher.close();
        }
    }

    private static void verifyTerminalOverflowIsReported() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> delivered = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            delivered.add(String.valueOf(params.get("turnId")));
        }, error -> { throw new AssertionError(error); });
        try {
            Object token = new Object();
            require(dispatcher.submit(token, "turn/started", Map.of("turnId", "block")),
                    "Could not block the dispatcher");
            require(entered.await(2, TimeUnit.SECONDS), "Dispatcher handler did not block");
            for (int i = 0; i < 64; i++) {
                require(dispatcher.submit(token, "turn/completed", Map.of("turnId", "done-" + i)),
                        "Protected completion unexpectedly rejected before the queue was full");
            }
            require(!dispatcher.submit(token, "turn/completed", Map.of("turnId", "overflow")),
                    "A saturated all-terminal queue MUST report rejection to the transport");
            require(dispatcher.queuedNotifications() <= 65,
                    "Saturated all-terminal queue grew without bounds");
            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Terminal queue did not drain");
            require(delivered.contains("done-0") && delivered.contains("done-63")
                            && !delivered.contains("overflow"),
                    "Accepted terminal events must retain FIFO order and identity");
        } finally {
            release.countDown();
            dispatcher.close();
        }
    }

    private static void verifyDeltaCoalescingPreservesTurnIds() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            received.add(params.get("turnId") + ":" + params.get("delta"));
        }, error -> { throw new AssertionError(error); });
        try {
            Object token = new Object();
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "threadId", "thread", "turnId", "block", "itemId", "answer", "delta", "blocking"));
            require(entered.await(2, TimeUnit.SECONDS), "Dispatcher worker did not start");
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "threadId", "thread", "turnId", "turn-A", "itemId", "answer", "delta", "A"));
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "threadId", "thread", "turnId", "turn-B", "itemId", "answer", "delta", "B"));
            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Distinct turn deltas did not drain");
            require(received.contains("turn-A:A") && received.contains("turn-B:B"),
                    "Distinct turn IDs MUST NOT share a coalesced delta");
        } finally {
            release.countDown();
            dispatcher.close();
        }
    }

    private static void verifyOtherMetadataPreventsMerge() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> delivered = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            delivered.add(params.get("channel") + ":" + params.get("delta"));
        }, error -> { throw new AssertionError(error); });
        try {
            Object token = new Object();
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "itemId", "block", "delta", "blocking"));
            require(entered.await(2, TimeUnit.SECONDS), "Dispatcher did not block");
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "turnId", "t", "itemId", "same", "channel", "commentary", "delta", "a"));
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "turnId", "t", "itemId", "same", "channel", "final", "delta", "b"));
            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Metadata deltas did not drain");
            require(delivered.contains("commentary:a") && delivered.contains("final:b"),
                    "Deltas with different metadata must not coalesce and lose their channel");
        } finally {
            release.countDown();
            dispatcher.close();
        }
    }

    private static void verifyContentIndexPreventsCrossSegmentMerge() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> delivered = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            delivered.add(params.get("contentIndex") + ":" + params.get("delta"));
        }, error -> { throw new AssertionError(error); });
        try {
            Object token = new Object();
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "turnId", "turn", "itemId", "block", "delta", "blocking"));
            require(entered.await(2, TimeUnit.SECONDS), "Dispatcher worker did not start");
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "turnId", "turn", "itemId", "shared", "contentIndex", 0, "delta", "zero"));
            dispatcher.submit(token, "item/agentMessage/delta", Map.of(
                    "turnId", "turn", "itemId", "shared", "contentIndex", 1, "delta", "one"));
            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Segments did not drain");
            require(delivered.contains("0:zero") && delivered.contains("1:one"),
                    "Different contentIndex values must not merge into a single delta");
        } finally {
            release.countDown();
            dispatcher.close();
        }
    }

    private static void verifyStructuredDeltasRemainDistinct() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Map<String, Object>> received = Collections.synchronizedList(new ArrayList<>());
        NotificationDispatcher dispatcher = new NotificationDispatcher((token, method, params) -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            received.add(params);
        }, error -> { throw new AssertionError(error); });
        try {
            Object token = new Object();
            require(dispatcher.submit(token, "item/agentMessage/delta",
                    Map.of("itemId", "blocking", "delta", "initial")),
                    "Could not block the structured-delta consumer");
            require(entered.await(2, TimeUnit.SECONDS), "Structured-delta consumer did not block");
            Map<String, Object> firstDelta = Map.of("type", "outputText", "text", "first");
            Map<String, Object> secondDelta = Map.of("type", "reasoning", "text", "second");
            require(dispatcher.submit(token, "item/agentMessage/delta",
                    Map.of("itemId", "typed", "turnId", "turn-1", "delta", firstDelta)),
                    "First structured delta was not accepted");
            require(dispatcher.submit(token, "item/agentMessage/delta",
                    Map.of("itemId", "typed", "turnId", "turn-1", "delta", secondDelta)),
                    "Second structured delta was not accepted");
            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Structured deltas did not drain");
            require(received.size() == 3, "Structured deltas were merged or lost");
            require(firstDelta.equals(received.get(1).get("delta"))
                    && secondDelta.equals(received.get(2).get("delta")),
                    "Typed notification metadata must be retained in event order");
            System.out.println("STRUCTURED NOTIFICATION DELTA REGRESSION PASSED");
        } finally {
            release.countDown();
            dispatcher.close();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
