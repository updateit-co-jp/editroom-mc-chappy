package jp.updateit.editroom.mcchappy.ui;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Serializes acknowledged prose-question replies for each originating run.
 * A reply is NEVER retried automatically: turn/steer changes server state.
 * If one send fails, later queued sends fail rather than arriving out of order.
 */
final class TextQuestionReplyQueue<R> {
    private final Map<R, CompletableFuture<Void>> tails = new IdentityHashMap<>();

    synchronized CompletableFuture<Void> enqueue(R run, Supplier<CompletableFuture<?>> send) {
        if (run == null || send == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Missing reply target"));
        }
        CompletableFuture<Void> predecessor = tails.getOrDefault(run, CompletableFuture.completedFuture(null));
        CompletableFuture<Void> next = predecessor.thenCompose(ignored -> {
            try {
                CompletableFuture<?> request = send.get();
                if (request == null) throw new IllegalStateException("Missing steering acknowledgement");
                return request.thenApply(result -> null);
            } catch (RuntimeException error) {
                return CompletableFuture.failedFuture(error);
            }
        });
        tails.put(run, next);
        next.whenComplete((ignored, error) -> {
            synchronized (TextQuestionReplyQueue.this) {
                if (tails.get(run) == next) tails.remove(run);
            }
        });
        return next;
    }
}
