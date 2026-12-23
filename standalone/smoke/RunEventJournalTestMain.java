package jp.updateit.editroom.mcchappy.ui;

import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.JsonValues;

public final class RunEventJournalTestMain {
    private RunEventJournalTestMain() { }

    public static void main(String[] args) throws Exception {
        RunEventJournal journal = new RunEventJournal();
        journal.record("turn/started", Map.of("threadId", "A", "turn", Map.of("id", "turn-A")));
        journal.record("item/started", item("answer-A", "", "final_answer"));
        var first = journal.record("item/agentMessage/delta", delta("answer-A", "Hello "));
        var old = journal.snapshot();
        var second = journal.record("item/agentMessage/delta", delta("answer-A", "world"));
        require(first.sequence() < second.sequence(), "monotonic live/replay watermark");
        require("world".equals(second.params().get("delta")), "observers must receive only the new delta");
        require(old.events().stream().anyMatch(e -> "Hello ".equals(e.params().get("delta"))),
                "published snapshots must remain immutable while streaming continues");
        require(journal.snapshot().events().stream().anyMatch(e -> "Hello world".equals(e.params().get("delta"))),
                "a reopened view must recover all accumulated background deltas");
        journal.record("item/completed", item("answer-A", "Hello world!", "final_answer"));
        require(journal.snapshot().events().stream().noneMatch(e -> e.method().endsWith("/delta")),
                "authoritative completion replaces deltas without duplicate output");
        require(journal.snapshot().events().stream().anyMatch(e -> e.method().equals("item/started")),
                "phase metadata survives replacement of streamed text");
        journal.record("turn/completed", Map.of("turn", Map.of("id", "turn-A", "status", "completed")));
        require(journal.snapshot().events().getLast().method().equals("turn/completed"),
                "the terminal event must follow the final response");

        RunEventJournal retries = new RunEventJournal();
        retries.record("turn/started", Map.of("turn", Map.of("id", "retry-1")));
        retries.record("turn/completed", Map.of("turn", Map.of("id", "retry-1", "status", "failed")));
        retries.record("turn/started", Map.of("turn", Map.of("id", "retry-2")));
        retries.record("turn/completed", Map.of("turn", Map.of("id", "retry-2", "status", "completed")));
        require(retries.snapshot().events().size() == 4,
                "retry event journal must not overwrite previous attempts");

        verifyAbbreviationSignal();
        verifyTypedDeltaReplay();
        verifyRetriedTurnItemIdentity();

        RunEventJournal bounded = new RunEventJournal();
        for (int i = 0; i < 1000; i++) {
            String id = "item-" + i;
            bounded.record("item/started", item(id, "", "commentary"));
            bounded.record("item/completed", item(id, "x".repeat(4000), "commentary"));
        }
        bounded.record("turn/completed", Map.of("turn", Map.of("id", "t", "status", "completed")));
        var result = bounded.snapshot();
        require(result.events().size() <= 512 && result.abbreviated(), "live cache is bounded and reports truncation");
        require(result.events().stream().anyMatch(e -> e.method().equals("turn/completed")),
                "cache pressure must never strand a finished turn at Thinking");
        require(result.events().stream().anyMatch(e -> "item-999".equals(JsonValues.nestedString(e.params(), "item", "id"))),
                "newest completed output must survive cache trimming");

        RunEventJournal large = new RunEventJournal();
        java.util.LinkedHashMap<String, Object> hugeItem = new java.util.LinkedHashMap<>();
        hugeItem.put("text", "z".repeat(100_000));
        hugeItem.put("id", "answer-large");
        hugeItem.put("phase", "final_answer");
        hugeItem.put("type", "agentMessage");
        java.util.LinkedHashMap<String, Object> hugeEvent = new java.util.LinkedHashMap<>();
        hugeEvent.put("item", hugeItem);
        hugeEvent.put("threadId", "large-thread");
        large.record("item/completed", hugeEvent);
        var retained = large.snapshot().events().getFirst().params();
        require("large-thread".equals(retained.get("threadId"))
                && "agentMessage".equals(JsonValues.nestedString(retained, "item", "type"))
                && "answer-large".equals(JsonValues.nestedString(retained, "item", "id")),
                "a large response must not consume its routing/phase metadata budget");
        require(large.snapshot().abbreviated(), "large display payloads must be marked abbreviated");

        RunEventJournal streaming = new RunEventJournal();
        Thread producer = new Thread(() -> {
            for (int i = 0; i < 2000; i++) streaming.record("item/agentMessage/delta", delta("live", "part-" + i));
        });
        producer.start();
        long watermark = 0;
        while (producer.isAlive()) {
            var snapshot = streaming.snapshot();
            require(snapshot.sequence() >= watermark, "concurrent snapshots never go backwards");
            watermark = snapshot.sequence();
        }
        producer.join();
        require(streaming.snapshot().events().size() == 1, "delta floods must coalesce, not queue unbounded events");
        System.out.println("RUN EVENT JOURNAL REPLAY / BOUNDS / CONCURRENCY TEST PASSED");
    }

    private static void verifyAbbreviationSignal() {
        var changes = new java.util.ArrayList<Map<String, String>>();
        var keys = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < 128; i++) {
            changes.add(Map.of("path", "src/File" + i));
            keys.put("k" + i, i);
        }
        RunEventJournal journal = new RunEventJournal();
        journal.record("item/started", Map.of("item", Map.of("id", "edit", "changes", changes)));
        journal.record("item/updated", Map.of("item", keys));
        journal.record("item/started", item("answer", "x".repeat(48_000), "commentary"));
        journal.record("item/agentMessage/delta", delta("answer", "x".repeat(16_000)));
        journal.record("item/completed", item("answer", "final", "commentary"));
        require(!journal.snapshot().abbreviated(),
                "exact limits, routing fields and normal completion must not imply omitted output");

        changes.add(Map.of("path", "src/last"));
        Map<String, Object> payload = Map.of("item", Map.of("id", "edit", "changes", changes));
        require(journal.record("ignored", payload) == null && !journal.snapshot().abbreviated(),
                "ignored events do not change replay flags");
        var live = journal.record("item/completed", payload);
        var replay = journal.snapshot();
        require(live.params().equals(payload) && changes.size() == 129 && replay.abbreviated()
                && JsonValues.array(JsonValues.object(replay.events().getLast().params().get("item"))
                        .get("changes")).size() == 128, "report a shortened list only in the replay");
        keys.put("overflow", 129);
        var map = new RunEventJournal();
        map.record("item/updated", Map.of("item", keys));
        require(map.snapshot().abbreviated(), "report dropped map entries");
        var nested = new RunEventJournal();
        Object part = "content";
        for (int i = 0; i < 13; i++) part = List.of(part);
        nested.record("item/updated", Map.of("item", part));
        require(nested.snapshot().abbreviated(), "report omitted nested values");
        var stream = new RunEventJournal();
        stream.record("item/agentMessage/delta", delta("answer", "x".repeat(16_000)));
        stream.record("item/agentMessage/delta", delta("answer", "tail"));
        require(stream.snapshot().abbreviated() && stream.snapshot().events().getFirst().params()
                .get("delta").toString().endsWith("tail"), "a bounded delta reports omissions and retains the tail");
    }

    private static void verifyTypedDeltaReplay() {
        RunEventJournal journal = new RunEventJournal();
        Map<String, Object> typedOne = Map.of("type", "outputText", "text", "one");
        Map<String, Object> typedTwo = Map.of("type", "reasoning", "text", "two");
        journal.record("item/agentMessage/delta", Map.of(
                "threadId", "thread", "turnId", "turn", "itemId", "item",
                "delta", typedOne));
        journal.record("item/agentMessage/delta", Map.of(
                "threadId", "thread", "turnId", "turn", "itemId", "item",
                "delta", typedTwo));
        var events = journal.snapshot().events();
        require(events.size() == 2 && typedOne.equals(events.get(0).params().get("delta"))
                        && typedTwo.equals(events.get(1).params().get("delta")),
                "Reopening the View must preserve ordered structured delta payloads");
    }

    private static void verifyRetriedTurnItemIdentity() {
        RunEventJournal journal = new RunEventJournal();
        journal.record("item/started", Map.of("turnId", "first", "item", Map.of("id", "shared")));
        journal.record("item/agentMessage/delta", Map.of("turnId", "first",
                "itemId", "shared", "delta", "previous"));
        journal.record("item/completed", Map.of("turnId", "first",
                "item", Map.of("id", "shared", "text", "first complete")));
        journal.record("item/started", Map.of("turnId", "second", "item", Map.of("id", "shared")));
        journal.record("item/agentMessage/delta", Map.of("turnId", "second",
                "itemId", "shared", "delta", "new"));
        // A completed retry must not overwrite the first attempt's item.
        journal.record("item/completed", Map.of("turnId", "second",
                "item", Map.of("id", "shared", "text", "second complete")));
        var events = journal.snapshot().events();
        require(events.stream().filter(e -> "item/completed".equals(e.method())).count() == 2,
                "Identical item IDs in different turns must remain separate");
        require(events.stream().filter(e -> "item/started".equals(e.method())).count() == 2,
                "Retried turns must retain their own start metadata");

        RunEventJournal incomplete = new RunEventJournal();
        incomplete.record("item/agentMessage/delta", Map.of("turnId", "first",
                "itemId", "shared", "delta", "first-only"));
        incomplete.record("item/agentMessage/delta", Map.of("turnId", "second",
                "itemId", "shared", "delta", "second-only"));
        incomplete.record("item/completed", Map.of("turnId", "second", "item", Map.of("id", "shared")));
        require(incomplete.snapshot().events().stream().anyMatch(e ->
                        "first-only".equals(e.params().get("delta"))),
                "Completing the second turn must not delete a previous turn's outstanding delta");
    }

    private static Map<String, Object> item(String id, String text, String phase) {
        return Map.of("threadId", "A", "item", Map.of("id", id, "type", "agentMessage", "phase", phase, "text", text));
    }
    private static Map<String, Object> delta(String id, String text) {
        return Map.of("threadId", "A", "itemId", id, "delta", text);
    }
    private static void require(boolean success, String message) {
        if (!success) throw new AssertionError(message);
    }
}
