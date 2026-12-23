package jp.updateit.editroom.mcchappy.ui;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Stress-checks that text notification pressure cannot delay protocol requests. */
public final class UiLatencyIsolationTestMain {
    private UiLatencyIsolationTestMain() {
    }

    public static void main(String[] args) throws Exception {
        CountDownLatch notificationEntered = new CountDownLatch(1);
        CountDownLatch releaseNotification = new CountDownLatch(1);
        NotificationDispatcher notifications = new NotificationDispatcher((token, method, params) -> {
            notificationEntered.countDown();
            try {
                releaseNotification.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, error -> {
            throw new AssertionError("Notification handler failed", error);
        });
        BoundedTaskDispatcher requests = new BoundedTaskDispatcher(
                "Codex latency isolation request test", 4);
        try {
            Object token = new Object();
            notifications.submit(token, "item/agentMessage/delta",
                    Map.of("itemId", "answer", "delta", "x"));
            require(notificationEntered.await(2, TimeUnit.SECONDS),
                    "Notification worker did not enter the simulated slow handler");

            long enqueueStarted = System.nanoTime();
            for (int index = 0; index < 200_000; index++) {
                notifications.submit(token, "item/agentMessage/delta",
                        Map.of("itemId", "answer", "delta", "x"));
            }
            long enqueueMillis = (System.nanoTime() - enqueueStarted) / 1_000_000L;
            require(enqueueMillis < 3_000L,
                    "Transport-facing enqueue path became CPU-bound: " + enqueueMillis + " ms");
            require(notifications.queuedNotifications() <= 3,
                    "Text deltas were not coalesced under sustained pressure");

            CountDownLatch requestHandled = new CountDownLatch(1);
            AtomicBoolean requestDiscarded = new AtomicBoolean();
            long requestStarted = System.nanoTime();
            require(requests.submit(requestHandled::countDown,
                    () -> requestDiscarded.set(true)), "Protocol request was rejected");
            require(requestHandled.await(500, TimeUnit.MILLISECONDS),
                    "Protocol request waited behind blocked text notification processing");
            long requestMillis = (System.nanoTime() - requestStarted) / 1_000_000L;
            require(requestMillis < 500L,
                    "Protocol request dispatcher latency exceeded the isolation bound");
            require(!requestDiscarded.get(), "Accepted protocol request was discarded");

            releaseNotification.countDown();
            require(notifications.awaitIdle(Duration.ofSeconds(5)),
                    "Notification dispatcher did not recover after pressure was released");
            require(requests.awaitIdle(Duration.ofSeconds(2)),
                    "Protocol request dispatcher did not become idle");
            System.out.println("UI LATENCY ISOLATION STRESS TEST PASSED: deltaEnqueue="
                    + enqueueMillis + "ms, requestDispatch=" + requestMillis + "ms");
        } finally {
            releaseNotification.countDown();
            requests.close();
            notifications.close();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
