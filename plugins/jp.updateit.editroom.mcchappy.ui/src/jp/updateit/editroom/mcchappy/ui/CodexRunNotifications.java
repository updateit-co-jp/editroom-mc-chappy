package jp.updateit.editroom.mcchappy.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.ToolTip;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;

/** Workbench-lifetime, non-modal notifications; no dependency on an open Codex View. */
final class CodexRunNotifications implements CodexTurnCoordinator.Observer, AutoCloseable {
    private final LinkedHashMap<String, CodexTurnCoordinator.Run> waiting = new LinkedHashMap<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private volatile boolean closed;
    private volatile SwtUiScheduler scheduler;
    private CodexTurnCoordinator.Run latestCompletion;
    private ToolTip popup;

    @Override public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) { }
    @Override public void onRunNotification(CodexTurnCoordinator.Run run, String method,
            Map<String, Object> params) { }
    @Override public CompletableFuture<Object> onRunServerRequest(CodexTurnCoordinator.Run run,
            ServerRequest request) { return null; }

    @Override
    public void onRunStatus(CodexTurnCoordinator.Run run, String status) {
        boolean changed;
        synchronized (waiting) {
            changed = run.needsUserInput()
                    ? waiting.put(run.localId(), run) == null
                    : waiting.remove(run.localId()) != null;
        }
        if (changed) schedule();
    }

    @Override
    public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) {
        synchronized (waiting) {
            waiting.remove(run.localId());
            latestCompletion = run;
        }
        schedule();
    }

    private void schedule() {
        if (closed || !scheduled.compareAndSet(false, true)) return;
        try {
            if (!PlatformUI.isWorkbenchRunning()) {
                scheduled.set(false);
                return;
            }
            SwtUiScheduler current = scheduler;
            if (current == null) {
                current = new SwtUiScheduler(PlatformUI.getWorkbench().getDisplay(), () -> true);
                scheduler = current;
            }
            current.async(this::show, () -> scheduled.set(false));
        } catch (RuntimeException error) {
            scheduled.set(false);
            CodexPlugin.logError("Unable to schedule Codex workbench notification", error);
        }
    }

    private void show() {
        scheduled.set(false);
        if (closed) return;
        CodexTurnCoordinator.Run target;
        int count;
        synchronized (waiting) {
            waiting.values().removeIf(run -> !run.busy() || !run.needsUserInput());
            count = waiting.size();
            target = count == 0 ? latestCompletion : waiting.values().iterator().next();
            latestCompletion = null;
        }
        if (popup != null && !popup.isDisposed()) popup.dispose();
        if (target == null) return;
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null) {
            IWorkbenchWindow[] windows = PlatformUI.getWorkbench().getWorkbenchWindows();
            if (windows.length == 0) return;
            window = windows[0];
        }
        Shell shell = window.getShell();
        if (shell == null || shell.isDisposed()) return;
        String heading = count > 0 ? UiMessages.text("notification.input", count)
                : target.failure() == null ? UiMessages.text("notification.finished")
                : UiMessages.text("notification.failed");
        String message = target.title() + "\n" + (count > 0
                ? UiMessages.text("notification.answer") : target.diagnostic());
        popup = new ToolTip(shell, SWT.BALLOON | (count > 0 || target.failure() != null
                ? SWT.ICON_WARNING : SWT.ICON_INFORMATION));
        popup.setText(heading);
        popup.setMessage(message);
        popup.setAutoHide(true);
        Rectangle bounds = shell.getBounds();
        popup.setLocation(bounds.x + Math.max(0, bounds.width - 32),
                bounds.y + Math.max(0, bounds.height - 56));
        IWorkbenchWindow owner = window;
        popup.addListener(SWT.Selection, event -> {
            try {
                if (!closed && owner.getActivePage() != null) {
                    var part = owner.getActivePage().showView("jp.updateit.editroom.mcchappy.ui.views.mcchappy");
                    if (part instanceof CodexView view) view.openRun(target);
                }
            } catch (org.eclipse.ui.PartInitException | RuntimeException error) {
                CodexPlugin.logError("Unable to open Codex notification thread", error);
            }
        });
        popup.setVisible(true);
        // Persistent fallback in Eclipse Error Log; the history row keeps
        // [needs input] until answered even after the native balloon disappears.
        CodexPlugin.logInfo(heading + ": " + target.title());
    }

    @Override
    public void close() {
        SwtUiScheduler current = scheduler;
        if (current != null) {
            current.async(() -> {
                if (popup != null && !popup.isDisposed()) popup.dispose();
                popup = null;
            }, null);
        }
        // Already queued notifications check closed; disposal still runs on the UI thread.
        closed = true;
        synchronized (waiting) {
            waiting.clear();
            latestCompletion = null;
        }
    }
}
