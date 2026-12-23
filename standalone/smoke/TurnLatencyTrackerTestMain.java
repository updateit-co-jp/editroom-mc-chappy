package jp.updateit.editroom.mcchappy.ui;

import java.util.concurrent.atomic.AtomicLong;

public final class TurnLatencyTrackerTestMain {
    private TurnLatencyTrackerTestMain() {
    }

    public static void main(String[] args) {
        AtomicLong now = new AtomicLong(1_000_000_000L);
        TurnLatencyTracker tracker = new TurnLatencyTracker(now::get);
        tracker.begin(true);
        advance(now, 25);
        tracker.markThreadReady();
        advance(now, 15);
        tracker.markTurnAccepted();
        advance(now, 10);
        tracker.markTurnStarted();
        advance(now, 9_950);
        tracker.markFirstOutput();
        advance(now, 50);
        TurnLatencyTracker.Snapshot snapshot = tracker.complete();

        require(snapshot != null, "snapshot missing");
        require(snapshot.newThread(), "new-thread marker missing");
        require(snapshot.threadReadyMillis() == 25L, "thread-ready timing mismatch");
        require(snapshot.turnAcceptedMillis() == 40L, "turn-accepted timing mismatch");
        require(snapshot.turnStartedMillis() == 50L, "turn-started timing mismatch");
        require(snapshot.firstOutputMillis() == 10_000L, "first-output timing mismatch");
        require(snapshot.completedMillis() == 10_050L, "completion timing mismatch");
        require(snapshot.summary().contains("first output 10.00 s"), "summary missing first-output timing");
        require(tracker.complete() == null, "tracker must reset after completion");

        tracker.begin(false);
        tracker.cancel();
        require(tracker.complete() == null, "cancel must clear active timing");
        System.out.println("TURN LATENCY TRACKER TEST PASSED");
    }

    private static void advance(AtomicLong now, long millis) {
        now.addAndGet(millis * 1_000_000L);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
