package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;
import jp.updateit.editroom.mcchappy.core.ThreadDetailsArchive;
import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;

/** Modeless snapshot viewer: fetch all server pages, paint only a bounded disk page. */
final class ThreadDetailsDialog extends TitleAreaDialog {
    private static final int PREVIOUS = 101, NEXT = 102, STOP = 103, RELOAD = 104, CHANGES = 105;
    private final String threadId;
    private final FileChangeSupport changes;
    private final Path cwd;
    private final CodexUiService service;
    private final SwtUiScheduler scheduler;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile ThreadDetailsArchive archive;
    private volatile boolean closed;
    private volatile boolean loading;
    private int pageIndex;
    private long renderGeneration;
    private Text body;
    private Label pageLabel;
    private Button previous, next, stop, reload;

    ThreadDetailsDialog(Shell parent, CodexUiService service, String threadId) {
        this(parent, service, threadId, null, null);
    }

    ThreadDetailsDialog(Shell parent, CodexUiService service, String threadId, FileChangeSupport changes, Path cwd) {
        super(parent);
        this.changes = changes;
        this.cwd = cwd;
        this.service = service;
        this.threadId = threadId;
        setShellStyle(SWT.SHELL_TRIM | SWT.RESIZE);
        setBlockOnOpen(false);
        scheduler = new SwtUiScheduler(parent.getDisplay(), () -> !closed);
    }

    @Override public void create() {
        super.create();
        setTitle(UiMessages.text("historyDetails.title"));
        load();
    }

    @Override protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        pageLabel = new Label(area, SWT.NONE);
        pageLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        body = new Text(area, SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL | SWT.BORDER);
        GridData data = new GridData(SWT.FILL, SWT.FILL, true, true);
        data.widthHint = 960;
        data.heightHint = 560;
        body.setLayoutData(data);
        body.setFont(JFaceResources.getTextFont());
        return area;
    }

    @Override protected void createButtonsForButtonBar(Composite parent) {
        if (changes != null) createButton(parent, CHANGES, UiMessages.text("view.changes.historyButton"), false);
        previous = createButton(parent, PREVIOUS, UiMessages.text("historyDetails.previous"), false);
        next = createButton(parent, NEXT, UiMessages.text("historyDetails.next"), false);
        stop = createButton(parent, STOP, UiMessages.text("historyDetails.stop"), false);
        reload = createButton(parent, RELOAD, UiMessages.text("historyDetails.reload"), false);
        createButton(parent, IDialogConstants.CLOSE_ID, UiMessages.text("historyDetails.close"), true);
    }

    @Override protected void buttonPressed(int id) {
        switch (id) {
        case CHANGES -> new ThreadChangesDialog(getShell(), service, changes, threadId, cwd).open();
        case PREVIOUS -> showPage(pageIndex - 1);
        case NEXT -> showPage(pageIndex + 1);
        case STOP -> { cancelled.set(true); stop.setEnabled(false); }
        case RELOAD -> load();
        default -> close();
        }
    }

    private void load() {
        if (loading || closed) return;
        loading = true;
        cancelled.set(false);
        pageIndex = 0;
        renderGeneration++;
        body.setText("");
        setMessage(UiMessages.text("historyDetails.loading", threadId));
        updateButtons();
        CompletableFuture.runAsync(() -> {
            String status;
            int turns = 0;
            try {
                ThreadDetailsArchive old = archive;
                if (old != null) old.close();
                archive = new ThreadDetailsArchive();
                HashSet<String> cursors = new HashSet<>();
                String cursor = null;
                boolean itemPages = false;
                do {
                    if (closed || cancelled.get()) break;
                    ThreadDetailsPage page = service.readThreadDetailsPage(threadId, cursor, itemPages).join();
                    if (closed || cancelled.get()) break;
                    archive.append(page.text());
                    turns += page.turns().size();
                    int count = turns;
                    scheduler.async(() -> {
                        if (body.isDisposed()) return;
                        setMessage(UiMessages.text("historyDetails.progress", count, archive.pageCount()));
                        if (body.getCharCount() == 0 && archive.pageCount() > 0) showPage(0);
                        updateButtons();
                    }, null);
                    itemPages = page.itemPages();
                    cursor = page.nextCursor();
                    if (cursor != null && !cursors.add(cursor)) {
                        throw new IllegalStateException("Repeated history cursor; partial history only");
                    }
                } while (cursor != null);
                status = UiMessages.text(cancelled.get() ? "historyDetails.cancelled" : "historyDetails.complete", turns);
            } catch (RuntimeException | IOException error) {
                Throwable cause = error;
                while (cause.getCause() != null) cause = cause.getCause();
                status = UiMessages.text("historyDetails.failed", cause.getMessage());
            } finally {
                if (closed && archive != null) closeArchive(archive);
            }
            String message = status;
            scheduler.async(() -> {
                loading = false;
                if (body.isDisposed()) return;
                setMessage(message);
                updateButtons();
            }, () -> loading = false);
        });
    }

    private void showPage(int index) {
        ThreadDetailsArchive source = archive;
        if (source == null || index < 0 || index >= source.pageCount()) return;
        pageIndex = index;
        long generation = ++renderGeneration;
        CompletableFuture.supplyAsync(() -> {
            try { return source.read(index); }
            catch (IOException error) { throw new java.util.concurrent.CompletionException(error); }
        }).whenComplete((text, error) -> scheduler.async(() -> {
            if (body.isDisposed() || generation != renderGeneration || source != archive) return;
            if (error != null) {
                setMessage(UiMessages.text("historyDetails.failed", error.getMessage()));
            } else {
                body.setText(text);
                body.setToolTipText(UiMessages.text("historyDetails.page", index + 1, source.pageCount()));
            }
            updateButtons();
        }, null));
    }

    private void updateButtons() {
        if (previous == null || previous.isDisposed()) return;
        int pages = archive == null ? 0 : archive.pageCount();
        pageLabel.setText(UiMessages.text("historyDetails.page", pages == 0 ? 0 : pageIndex + 1, pages));
        previous.setEnabled(pageIndex > 0);
        next.setEnabled(pageIndex + 1 < pages);
        stop.setEnabled(loading && !cancelled.get());
        reload.setEnabled(!loading);
    }

    @Override public boolean close() {
        closed = true;
        cancelled.set(true);
        renderGeneration++;
        ThreadDetailsArchive existing = archive;
        if (existing != null) CompletableFuture.runAsync(() -> closeArchive(existing));
        return super.close();
    }

    private static void closeArchive(ThreadDetailsArchive archive) {
        try { archive.close(); }
        catch (IOException error) { CodexPlugin.logError("Unable to remove temporary history files", error); }
    }
}
