package jp.updateit.editroom.mcchappy.ui;

import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * Records client-side turn milestones without blocking the UI or protocol threads.
 */
final class TurnLatencyTracker {
    record Snapshot(boolean newThread, long threadReadyMillis, long turnAcceptedMillis,
            long turnStartedMillis, long firstOutputMillis, long completedMillis) {
        String summary() {
            String first = firstOutputMillis < 0 ? "n/a" : formatMillis(firstOutputMillis);
            String total = completedMillis < 0 ? "n/a" : formatMillis(completedMillis);
            return "Turn timing: first output " + first
                    + ", completed " + total
                    + ", thread ready " + formatOptional(threadReadyMillis)
                    + ", turn accepted " + formatOptional(turnAcceptedMillis)
                    + ", turn started " + formatOptional(turnStartedMillis)
                    + (newThread ? " (new thread)" : " (existing thread)");
        }

        private static String formatOptional(long millis) {
            return millis < 0 ? "n/a" : formatMillis(millis);
        }

        private static String formatMillis(long millis) {
            if (millis < 1000L) {
                return millis + " ms";
            }
            return String.format(Locale.ROOT, "%.2f s", millis / 1000.0d);
        }
    }

    private static final long UNSET = Long.MIN_VALUE;

    private final LongSupplier nanoClock;
    private long started = UNSET;
    private long threadReady = UNSET;
    private long turnAccepted = UNSET;
    private long turnStarted = UNSET;
    private long firstOutput = UNSET;
    private boolean newThread;

    TurnLatencyTracker() {
        this(System::nanoTime);
    }

    TurnLatencyTracker(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    synchronized void begin(boolean startsNewThread) {
        started = nanoClock.getAsLong();
        threadReady = UNSET;
        turnAccepted = UNSET;
        turnStarted = UNSET;
        firstOutput = UNSET;
        newThread = startsNewThread;
    }

    synchronized void markThreadReady() {
        threadReady = markOnce(threadReady);
    }

    synchronized void markTurnAccepted() {
        turnAccepted = markOnce(turnAccepted);
    }

    synchronized void markTurnStarted() {
        turnStarted = markOnce(turnStarted);
    }

    synchronized void markFirstOutput() {
        firstOutput = markOnce(firstOutput);
    }

    synchronized long currentElapsedMillis() {
        if (started == UNSET) {
            return -1L;
        }
        return Math.max(0L, (nanoClock.getAsLong() - started) / 1_000_000L);
    }

    synchronized Snapshot complete() {
        if (started == UNSET) {
            return null;
        }
        long completed = nanoClock.getAsLong();
        Snapshot snapshot = new Snapshot(newThread,
                elapsedMillis(threadReady),
                elapsedMillis(turnAccepted),
                elapsedMillis(turnStarted),
                elapsedMillis(firstOutput),
                elapsedMillis(completed));
        reset();
        return snapshot;
    }

    synchronized void cancel() {
        reset();
    }

    private long markOnce(long value) {
        if (started == UNSET || value != UNSET) {
            return value;
        }
        return nanoClock.getAsLong();
    }

    private long elapsedMillis(long milestone) {
        if (started == UNSET || milestone == UNSET) {
            return -1L;
        }
        return Math.max(0L, (milestone - started) / 1_000_000L);
    }

    private void reset() {
        started = UNSET;
        threadReady = UNSET;
        turnAccepted = UNSET;
        turnStarted = UNSET;
        firstOutput = UNSET;
        newThread = false;
    }
}
