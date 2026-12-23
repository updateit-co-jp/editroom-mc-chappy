package jp.updateit.editroom.mcchappy.ui;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns SVN work for exactly one run, including background execution. */
final class SvnCallRegistry {
    private final Set<Call> active = ConcurrentHashMap.newKeySet();
    private boolean closed;
    synchronized Call register() {
        if (closed) throw new CancellationException("Turn already finished");
        Call c = new Call(); active.add(c); return c;
    }
    synchronized void cancelAll() { closed=true; active.forEach(Call::cancel); active.clear(); }
    final class Call implements AutoCloseable {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private Future<?> worker;
        private Runnable onCancel = () -> { };
        synchronized void onCancel(Runnable action) { onCancel=action; if(cancelled.get())action.run(); }
        boolean cancelled() { return cancelled.get(); }
        synchronized void attach(Future<?> f) { worker=f; if(cancelled.get())f.cancel(true); }
        synchronized void cancel() { cancelled.set(true); if(worker!=null)worker.cancel(true); onCancel.run(); }
        @Override public void close() { active.remove(this); }
    }
}
