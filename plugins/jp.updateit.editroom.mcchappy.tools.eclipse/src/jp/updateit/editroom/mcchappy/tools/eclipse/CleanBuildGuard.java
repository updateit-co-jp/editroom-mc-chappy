package jp.updateit.editroom.mcchappy.tools.eclipse;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

final class CleanBuildGuard {
    private static final long MINIMUM_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(5);

    private final AtomicBoolean reserved = new AtomicBoolean();
    private final AtomicLong nextAllowedNanos = new AtomicLong();

    boolean tryReserve() {
        long now = System.nanoTime();
        if (now < nextAllowedNanos.get() || !reserved.compareAndSet(false, true)) {
            return false;
        }
        if (now < nextAllowedNanos.get()) {
            reserved.set(false);
            return false;
        }
        return true;
    }

    void release() {
        nextAllowedNanos.set(System.nanoTime() + MINIMUM_INTERVAL_NANOS);
        reserved.set(false);
    }
}
