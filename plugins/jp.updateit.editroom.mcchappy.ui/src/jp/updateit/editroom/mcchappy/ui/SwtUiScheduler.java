package jp.updateit.editroom.mcchappy.ui;

import java.util.Objects;
import java.util.function.BooleanSupplier;

import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;

/**
 * Schedules SWT work without ever calling {@link Display#timerExec(int, Runnable)}
 * from a non-UI thread. The unavailable callback must not touch SWT because it
 * may run on the caller thread when the Display or owner has already been disposed.
 */
final class SwtUiScheduler {
    interface Backend {
        boolean isDisposed();

        boolean isUiThread();

        void asyncExec(Runnable runnable);

        void timerExec(int delayMillis, Runnable runnable);
    }

    private final Backend backend;
    private final BooleanSupplier ownerAvailable;

    SwtUiScheduler(Display display, BooleanSupplier ownerAvailable) {
        this(new DisplayBackend(Objects.requireNonNull(display, "display")), ownerAvailable);
    }

    SwtUiScheduler(Backend backend, BooleanSupplier ownerAvailable) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.ownerAvailable = Objects.requireNonNull(ownerAvailable, "ownerAvailable");
    }

    void async(Runnable runnable, Runnable unavailable) {
        if (runnable == null || !available()) {
            runUnavailable(unavailable);
            return;
        }
        try {
            backend.asyncExec(() -> runIfAvailable(runnable, unavailable));
        } catch (SWTException | IllegalStateException error) {
            runUnavailable(unavailable);
        }
    }

    void timer(int delayMillis, Runnable runnable, Runnable unavailable) {
        if (runnable == null || !available()) {
            runUnavailable(unavailable);
            return;
        }
        Runnable scheduleTimer = () -> {
            if (!available()) {
                runUnavailable(unavailable);
                return;
            }
            try {
                backend.timerExec(Math.max(0, delayMillis),
                        () -> runIfAvailable(runnable, unavailable));
            } catch (SWTException | IllegalStateException error) {
                runUnavailable(unavailable);
            }
        };
        if (backend.isUiThread()) {
            scheduleTimer.run();
            return;
        }
        try {
            backend.asyncExec(scheduleTimer);
        } catch (SWTException | IllegalStateException error) {
            runUnavailable(unavailable);
        }
    }

    private boolean available() {
        return !backend.isDisposed() && ownerAvailable.getAsBoolean();
    }

    private void runIfAvailable(Runnable runnable, Runnable unavailable) {
        if (!available()) {
            runUnavailable(unavailable);
            return;
        }
        runnable.run();
    }

    private static void runUnavailable(Runnable unavailable) {
        if (unavailable == null) {
            return;
        }
        try {
            unavailable.run();
        } catch (RuntimeException ignored) {
            // Disposal fallback must not turn a lost UI callback into another failure.
        }
    }

    private static final class DisplayBackend implements Backend {
        private final Display display;

        private DisplayBackend(Display display) {
            this.display = display;
        }

        @Override
        public boolean isDisposed() {
            return display.isDisposed();
        }

        @Override
        public boolean isUiThread() {
            return Display.getCurrent() == display;
        }

        @Override
        public void asyncExec(Runnable runnable) {
            display.asyncExec(runnable);
        }

        @Override
        public void timerExec(int delayMillis, Runnable runnable) {
            display.timerExec(delayMillis, runnable);
        }
    }
}
