package jp.updateit.editroom.mcchappy.ui;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class BoundedTaskDispatcherTestMain {
    private BoundedTaskDispatcherTestMain() {
    }

    public static void main(String[] args) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger discarded = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        BoundedTaskDispatcher dispatcher = new BoundedTaskDispatcher(
                "Codex request dispatcher test", 4);
        try {
            require(dispatcher.submit(() -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                completed.incrementAndGet();
            }, discarded::incrementAndGet), "Initial request was rejected");
            require(entered.await(2, TimeUnit.SECONDS), "Request worker did not start");

            for (int index = 0; index < 4; index++) {
                require(dispatcher.submit(completed::incrementAndGet, discarded::incrementAndGet),
                        "Bounded request queue rejected an in-range task");
            }
            require(!dispatcher.submit(completed::incrementAndGet, discarded::incrementAndGet),
                    "Request queue must reject work beyond its fixed bound");
            require(discarded.get() == 1, "Rejected request was not completed through discard");
            require(dispatcher.queuedTasks() <= 5,
                    "Active plus queued protocol requests must stay bounded");

            release.countDown();
            require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Request queue did not drain");
            require(completed.get() == 5, "Accepted protocol requests were not dispatched");
        } finally {
            release.countDown();
            dispatcher.close();
        }

        verifyCloseDiscardsQueuedRequests();
        System.out.println("BOUNDED PROTOCOL REQUEST DISPATCH TEST PASSED");
    }

    private static void verifyCloseDiscardsQueuedRequests() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger discarded = new AtomicInteger();
        BoundedTaskDispatcher dispatcher = new BoundedTaskDispatcher(
                "Codex request close test", 2);
        require(dispatcher.submit(() -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, discarded::incrementAndGet), "Blocking request was rejected");
        require(entered.await(2, TimeUnit.SECONDS), "Close test worker did not start");
        require(dispatcher.submit(() -> { }, discarded::incrementAndGet),
                "Queued request was rejected");
        dispatcher.close();
        release.countDown();
        require(discarded.get() == 1,
                "Closing the dispatcher must complete queued request futures");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
