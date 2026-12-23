package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class TextQuestionReplyQueueTestMain {
    private TextQuestionReplyQueueTestMain() { }

    public static void main(String[] args) {
        TextQuestionReplyQueue<Object> queue = new TextQuestionReplyQueue<>();
        Object run = new Object();
        Object otherRun = new Object();
        List<String> calls = new ArrayList<>();
        CompletableFuture<Object> firstAck = new CompletableFuture<>();
        CompletableFuture<Object> secondAck = new CompletableFuture<>();
        CompletableFuture<Void> a = queue.enqueue(run, () -> {
            calls.add("first");
            return firstAck;
        });
        CompletableFuture<Void> b = queue.enqueue(run, () -> {
            calls.add("second");
            return secondAck;
        });
        require(calls.equals(List.of("first")), "Second reply must await the first acknowledgement");
        CompletableFuture<Void> parallel = queue.enqueue(otherRun, () -> {
            calls.add("other");
            return CompletableFuture.completedFuture(null);
        });
        require(parallel.isDone() && calls.equals(List.of("first", "other")),
                "Independent threads must not block each other");
        firstAck.complete(null);
        require(a.isDone() && calls.equals(List.of("first", "other", "second")),
                "Replies must be sent in question order");
        secondAck.complete(null);
        require(b.isDone(), "Second reply should complete after its acknowledgement");
        CompletableFuture<Object> failure = new CompletableFuture<>();
        CompletableFuture<Void> c = queue.enqueue(run, () -> failure);
        CompletableFuture<Void> d = queue.enqueue(run, () -> {
            calls.add("not-sent-after-failure");
            return CompletableFuture.completedFuture(null);
        });
        failure.completeExceptionally(new IllegalStateException("turn ended"));
        try { c.join(); throw new AssertionError("Failed acknowledgement must fail"); }
        catch (CompletionException expected) { /* expected */ }
        try { d.join(); throw new AssertionError("Queued reply must not be sent after failure"); }
        catch (CompletionException expected) { /* expected */ }
        require(!calls.contains("not-sent-after-failure"), "Never silently skip a failed prior reply");
        queue.enqueue(run, () -> {
            calls.add("subsequent-explicit-retry");
            return CompletableFuture.completedFuture(null);
        }).join();
        require(calls.contains("subsequent-explicit-retry"), "New explicit replies remain possible");
        System.out.println("TEXT QUESTION REPLY SERIALIZATION TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
