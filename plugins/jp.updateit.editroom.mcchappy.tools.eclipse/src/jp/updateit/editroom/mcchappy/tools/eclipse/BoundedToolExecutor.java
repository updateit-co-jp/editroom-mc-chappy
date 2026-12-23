package jp.updateit.editroom.mcchappy.tools.eclipse;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

final class BoundedToolExecutor implements AutoCloseable {
    private static final int MAX_QUEUED_TASKS = 16;

    private final ThreadPoolExecutor executor;
    private final AtomicBoolean closed = new AtomicBoolean();

    BoundedToolExecutor(String threadName) {
        String safeName = threadName == null || threadName.isBlank()
                ? "Codex Eclipse tool"
                : threadName;
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, safeName);
            thread.setDaemon(true);
            return thread;
        };
        executor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_QUEUED_TASKS),
                factory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    <T> CompletableFuture<T> submit(Supplier<T> operation) {
        Objects.requireNonNull(operation, "operation");
        QueuedOperation<T> queued = new QueuedOperation<>(operation);
        if (closed.get()) {
            queued.reject(new IllegalStateException("Eclipse tool executor is closed"));
            return queued.future();
        }
        try {
            executor.execute(queued);
        } catch (RejectedExecutionException rejected) {
            queued.reject(new IllegalStateException(
                    "Eclipse tool queue is saturated (limit " + MAX_QUEUED_TASKS + ")", rejected));
        }
        return queued.future();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<Runnable> abandoned = executor.shutdownNow();
        IllegalStateException failure = new IllegalStateException("Eclipse tool executor closed");
        for (Runnable task : abandoned) {
            if (task instanceof QueuedOperation<?> queued) {
                queued.reject(failure);
            }
        }
    }

    private static final class QueuedOperation<T> implements Runnable {
        private final Supplier<T> operation;
        private final CompletableFuture<T> future = new CompletableFuture<>();

        private QueuedOperation(Supplier<T> operation) {
            this.operation = operation;
        }

        private CompletableFuture<T> future() {
            return future;
        }

        private void reject(Throwable error) {
            future.completeExceptionally(error);
        }

        @Override
        public void run() {
            if (future.isDone()) {
                return;
            }
            try {
                future.complete(operation.get());
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        }
    }
}
