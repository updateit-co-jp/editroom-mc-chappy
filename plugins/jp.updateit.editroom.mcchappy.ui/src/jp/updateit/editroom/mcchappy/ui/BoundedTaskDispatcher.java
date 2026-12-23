package jp.updateit.editroom.mcchappy.ui;

import java.time.Duration;
import java.util.ArrayDeque;

/**
 * Runs latency-sensitive protocol tasks away from both the JSON-RPC reader and
 * the ordinary notification parser. The fixed queue prevents a disconnected or
 * stalled UI from retaining an unbounded number of request payloads.
 */
final class BoundedTaskDispatcher implements AutoCloseable {
    private static final int DEFAULT_MAX_QUEUE_SIZE = 8;

    private final Object monitor = new Object();
    private final ArrayDeque<Task> queue = new ArrayDeque<>();
    private final int maxQueueSize;
    private final Thread worker;
    private boolean closed;
    private boolean handling;

    BoundedTaskDispatcher(String threadName) {
        this(threadName, DEFAULT_MAX_QUEUE_SIZE);
    }

    BoundedTaskDispatcher(String threadName, int maxQueueSize) {
        this.maxQueueSize = Math.max(1, maxQueueSize);
        worker = new Thread(this::runLoop,
                threadName == null || threadName.isBlank()
                        ? "Codex bounded task dispatcher"
                        : threadName);
        worker.setDaemon(true);
        worker.start();
    }

    boolean submit(Runnable task, Runnable discardTask) {
        if (task == null) {
            discard(discardTask);
            return false;
        }
        boolean accepted;
        synchronized (monitor) {
            accepted = !closed && queue.size() < maxQueueSize;
            if (accepted) {
                queue.addLast(new Task(task, discardTask));
                monitor.notifyAll();
            }
        }
        if (!accepted) {
            // CompletableFuture callbacks may run synchronously. Keep them outside the
            // dispatcher monitor so rejection never extends the protocol-reader lock path.
            discard(discardTask);
        }
        return accepted;
    }

    int queuedTasks() {
        synchronized (monitor) {
            return queue.size() + (handling ? 1 : 0);
        }
    }

    boolean awaitIdle(Duration timeout) throws InterruptedException {
        long remainingNanos = Math.max(0L, timeout == null ? 0L : timeout.toNanos());
        long deadline = System.nanoTime() + remainingNanos;
        synchronized (monitor) {
            while ((!queue.isEmpty() || handling) && remainingNanos > 0L) {
                monitor.wait(Math.max(1L, remainingNanos / 1_000_000L));
                remainingNanos = deadline - System.nanoTime();
            }
            return queue.isEmpty() && !handling;
        }
    }

    private void runLoop() {
        while (true) {
            Task next;
            synchronized (monitor) {
                while (queue.isEmpty() && !closed) {
                    try {
                        monitor.wait();
                    } catch (InterruptedException interrupted) {
                        if (closed) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
                if (closed && queue.isEmpty()) {
                    return;
                }
                next = queue.removeFirst();
                handling = true;
            }
            try {
                next.task.run();
            } catch (Throwable error) {
                next.discard();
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
        ArrayDeque<Task> discarded;
        synchronized (monitor) {
            if (closed) {
                return;
            }
            closed = true;
            discarded = new ArrayDeque<>(queue);
            queue.clear();
            monitor.notifyAll();
        }
        discarded.forEach(Task::discard);
        worker.interrupt();
    }

    private static void discard(Runnable discardTask) {
        if (discardTask == null) {
            return;
        }
        try {
            discardTask.run();
        } catch (RuntimeException ignored) {
            // Closing or rejecting a task must not block the dispatcher caller.
        }
    }

    private static final class Task {
        private final Runnable task;
        private final Runnable discardTask;

        private Task(Runnable task, Runnable discardTask) {
            this.task = task;
            this.discardTask = discardTask;
        }

        private void discard() {
            BoundedTaskDispatcher.discard(discardTask);
        }
    }
}
