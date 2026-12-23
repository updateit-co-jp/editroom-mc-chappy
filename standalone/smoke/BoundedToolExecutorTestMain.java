package jp.updateit.editroom.mcchappy.tools.eclipse;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class BoundedToolExecutorTestMain {
    private BoundedToolExecutorTestMain() {
    }

    public static void main(String[] args) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BoundedToolExecutor executor = new BoundedToolExecutor("test-tool")) {
            CompletableFuture<Integer> active = executor.submit(() -> {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return 1;
            });
            require(started.await(2, TimeUnit.SECONDS), "active tool did not start");
            ArrayList<CompletableFuture<Integer>> queued = new ArrayList<>();
            for (int index = 0; index < 16; index++) {
                int value = index;
                queued.add(executor.submit(() -> value));
            }
            CompletableFuture<Integer> rejected = executor.submit(() -> 99);
            try {
                rejected.get(2, TimeUnit.SECONDS);
                throw new AssertionError("tool queue overflow was accepted");
            } catch (ExecutionException expected) {
                require(String.valueOf(expected.getCause().getMessage()).contains("saturated"),
                        "unexpected queue rejection: " + expected.getCause());
            }
            release.countDown();
            require(active.get(2, TimeUnit.SECONDS) == 1, "active tool did not finish");
            for (CompletableFuture<Integer> future : queued) {
                future.get(2, TimeUnit.SECONDS);
            }
        } finally {
            release.countDown();
        }

        CountDownLatch closeStarted = new CountDownLatch(1);
        BoundedToolExecutor closing = new BoundedToolExecutor("closing-tool");
        CompletableFuture<Integer> activeOnClose = closing.submit(() -> {
            closeStarted.countDown();
            try {
                Thread.sleep(30_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return 1;
        });
        require(closeStarted.await(2, TimeUnit.SECONDS), "close-test tool did not start");
        CompletableFuture<Integer> abandoned = closing.submit(() -> 2);
        closing.close();
        try {
            abandoned.get(2, TimeUnit.SECONDS);
            throw new AssertionError("abandoned tool future was not failed on close");
        } catch (ExecutionException expected) {
            require(String.valueOf(expected.getCause().getMessage()).contains("closed"),
                    "unexpected abandoned task failure: " + expected.getCause());
        }
        activeOnClose.get(2, TimeUnit.SECONDS);

        CleanBuildGuard guard = new CleanBuildGuard();
        require(guard.tryReserve(), "first clean build reservation was rejected");
        require(!guard.tryReserve(), "concurrent clean build reservation was accepted");
        guard.release();
        require(!guard.tryReserve(), "clean build cooldown was not enforced");
        System.out.println("BOUNDED ECLIPSE TOOL EXECUTOR TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
