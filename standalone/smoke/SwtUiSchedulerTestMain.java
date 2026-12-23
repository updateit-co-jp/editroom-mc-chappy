package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class SwtUiSchedulerTestMain {
    public static void main(String[] args) {
        timerRegistrationIsMarshalledToUiThread();
        timerCanBeRegisteredDirectlyOnUiThread();
        queuedWorkHonorsOwnerDisposal();
        timerCallbackHonorsOwnerDisposal();
        rejectedDispatchUsesFallback();
        disposedDisplayRejectsWorkWithoutThrowing();
        System.out.println("SWT UI SCHEDULER TEST PASSED");
    }

    private static void timerRegistrationIsMarshalledToUiThread() {
        FakeBackend backend = new FakeBackend();
        AtomicBoolean owner = new AtomicBoolean(true);
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger unavailable = new AtomicInteger();
        SwtUiScheduler scheduler = new SwtUiScheduler(backend, owner::get);

        scheduler.timer(25, ran::incrementAndGet, unavailable::incrementAndGet);
        require(backend.asyncQueue.size() == 1, "background timer registration must be queued with asyncExec");
        require(backend.timerQueue.isEmpty(), "timerExec must not be called from the background thread");

        backend.runNextAsyncOnUiThread();
        require(backend.timerQueue.size() == 1, "timerExec must be registered after entering the UI thread");
        require(backend.lastDelayMillis == 25, "timer delay must be preserved");

        backend.runNextTimerOnUiThread();
        require(ran.get() == 1, "timer callback must run once");
        require(unavailable.get() == 0, "available timer must not invoke fallback");
    }

    private static void timerCanBeRegisteredDirectlyOnUiThread() {
        FakeBackend backend = new FakeBackend();
        backend.uiThread = true;
        AtomicInteger ran = new AtomicInteger();
        SwtUiScheduler scheduler = new SwtUiScheduler(backend, () -> true);

        scheduler.timer(0, ran::incrementAndGet, null);
        require(backend.asyncQueue.isEmpty(), "UI-thread timer registration must not enqueue an extra async hop");
        require(backend.timerQueue.size() == 1, "UI-thread timer registration must call timerExec directly");
        backend.runNextTimerOnUiThread();
        require(ran.get() == 1, "direct timer callback must run");
    }

    private static void queuedWorkHonorsOwnerDisposal() {
        FakeBackend backend = new FakeBackend();
        AtomicBoolean owner = new AtomicBoolean(true);
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger unavailable = new AtomicInteger();
        SwtUiScheduler scheduler = new SwtUiScheduler(backend, owner::get);

        scheduler.async(ran::incrementAndGet, unavailable::incrementAndGet);
        owner.set(false);
        backend.runNextAsyncOnUiThread();
        require(ran.get() == 0, "work must not run after owner disposal");
        require(unavailable.get() == 1, "owner disposal must complete the fallback path");
    }


    private static void timerCallbackHonorsOwnerDisposal() {
        FakeBackend backend = new FakeBackend();
        backend.uiThread = true;
        AtomicBoolean owner = new AtomicBoolean(true);
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger unavailable = new AtomicInteger();
        SwtUiScheduler scheduler = new SwtUiScheduler(backend, owner::get);

        scheduler.timer(10, ran::incrementAndGet, unavailable::incrementAndGet);
        owner.set(false);
        backend.runNextTimerOnUiThread();
        require(ran.get() == 0, "timer work must not run after owner disposal");
        require(unavailable.get() == 1, "timer owner disposal must complete the fallback path");
    }

    private static void rejectedDispatchUsesFallback() {
        FakeBackend backend = new FakeBackend();
        AtomicInteger unavailable = new AtomicInteger();
        SwtUiScheduler scheduler = new SwtUiScheduler(backend, () -> true);

        backend.rejectAsync = true;
        scheduler.async(() -> { throw new AssertionError("must not run"); }, unavailable::incrementAndGet);
        scheduler.timer(10, () -> { throw new AssertionError("must not run"); }, unavailable::incrementAndGet);
        require(unavailable.get() == 2, "async dispatch rejection must complete both fallback paths");

        backend.rejectAsync = false;
        backend.uiThread = true;
        backend.rejectTimer = true;
        scheduler.timer(10, () -> { throw new AssertionError("must not run"); }, unavailable::incrementAndGet);
        require(unavailable.get() == 3, "timer registration rejection must complete the fallback path");
    }

    private static void disposedDisplayRejectsWorkWithoutThrowing() {
        FakeBackend backend = new FakeBackend();
        backend.disposed = true;
        AtomicInteger unavailable = new AtomicInteger();
        SwtUiScheduler scheduler = new SwtUiScheduler(backend, () -> true);

        scheduler.async(() -> { throw new AssertionError("must not run"); }, unavailable::incrementAndGet);
        scheduler.timer(10, () -> { throw new AssertionError("must not run"); }, unavailable::incrementAndGet);
        require(unavailable.get() == 2, "disposed display must use fallback for both work types");
        require(backend.asyncQueue.isEmpty(), "disposed display must not enqueue work");
        require(backend.timerQueue.isEmpty(), "disposed display must not register timers");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeBackend implements SwtUiScheduler.Backend {
        private final ArrayDeque<Runnable> asyncQueue = new ArrayDeque<>();
        private final ArrayDeque<Runnable> timerQueue = new ArrayDeque<>();
        private boolean disposed;
        private boolean uiThread;
        private boolean rejectAsync;
        private boolean rejectTimer;
        private int lastDelayMillis = -1;

        @Override
        public boolean isDisposed() {
            return disposed;
        }

        @Override
        public boolean isUiThread() {
            return uiThread;
        }

        @Override
        public void asyncExec(Runnable runnable) {
            if (rejectAsync) {
                throw new IllegalStateException("async rejected");
            }
            asyncQueue.addLast(runnable);
        }

        @Override
        public void timerExec(int delayMillis, Runnable runnable) {
            if (rejectTimer) {
                throw new IllegalStateException("timer rejected");
            }
            if (!uiThread) {
                throw new AssertionError("timerExec invoked outside the UI thread");
            }
            lastDelayMillis = delayMillis;
            timerQueue.addLast(runnable);
        }

        private void runNextAsyncOnUiThread() {
            Runnable runnable = asyncQueue.removeFirst();
            boolean previous = uiThread;
            uiThread = true;
            try {
                runnable.run();
            } finally {
                uiThread = previous;
            }
        }

        private void runNextTimerOnUiThread() {
            Runnable runnable = timerQueue.removeFirst();
            boolean previous = uiThread;
            uiThread = true;
            try {
                runnable.run();
            } finally {
                uiThread = previous;
            }
        }
    }
}
