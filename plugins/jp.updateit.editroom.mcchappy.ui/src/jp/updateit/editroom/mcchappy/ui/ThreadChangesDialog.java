package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/** One row per file per request, including locally saved diff-only turn results. */
final class ThreadChangesDialog extends TitleAreaDialog {
    private static final int COMPARE = 101, REVEAL = 102;
    private static final int REFRESH_MILLIS = 500;
    private final String threadId;
    private final String filterTurn;
    private volatile boolean partial;
    private boolean loading = true;
    private boolean loadFailed;
    private final Path cwd;
    private final CodexUiService service;
    private final FileChangeSupport changes;
    private final SwtUiScheduler scheduler;
    private volatile boolean closed;
    private List<HistoricalChangeReference> rows = List.of();
    private Table table;

    ThreadChangesDialog(Shell parent, CodexUiService service, FileChangeSupport changes, String threadId, Path cwd) {
        this(parent, service, changes, threadId, cwd, null);
    }

    ThreadChangesDialog(Shell parent, CodexUiService service, FileChangeSupport changes,
            String threadId, Path cwd, String filterTurn) {
        super(parent);
        this.filterTurn = filterTurn;
        this.service = service;
        this.changes = changes;
        this.threadId = threadId;
        this.cwd = cwd;
        setShellStyle(SWT.SHELL_TRIM | SWT.RESIZE);
        setBlockOnOpen(false);
        scheduler = new SwtUiScheduler(parent.getDisplay(), () -> !closed);
    }

    @Override public void create() {
        super.create();
        setTitle(UiMessages.text("view.changes.allTitle"));
        setMessage(UiMessages.text("view.changes.loading"));
        scheduleRefresh();
        CompletableFuture.supplyAsync(this::loadRows).whenComplete((loaded, error) -> scheduler.async(() -> {
            if (table.isDisposed()) return;
            loading = false;
            if (error != null) {
                loadFailed = true;
                CodexPlugin.logError("Unable to load file change history for " + threadId, error);
            }
            // A response queued before a new completion must not replace newer
            // rows with the worker's older snapshot.
            refreshRows();
        }, null));
    }

    private void scheduleRefresh() {
        scheduler.timer(REFRESH_MILLIS, () -> {
            if (table == null || table.isDisposed()) return;
            refreshRows();
            scheduleRefresh();
        }, null);
    }

    /** Only the in-memory index is polled; disk and history RPCs stay in loadRows. */
    private void refreshRows() {
        if (closed || table == null || table.isDisposed()) return;
        showRows(snapshotRows());
        if (loading) return;
        if (loadFailed && rows.isEmpty()) setMessage(UiMessages.text("view.changes.loadFailed"));
        else setMessage(partial || loadFailed ? UiMessages.text("view.changes.partial", rows.size())
                : UiMessages.text("view.changes.all", rows.size()));
    }

    @Override protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        table = new Table(area, SWT.VIRTUAL | SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        GridData data = new GridData(SWT.FILL, SWT.FILL, true, true);
        data.widthHint = 980;
        data.heightHint = 540;
        table.setLayoutData(data);
        String[] keys = { "view.changes.turn", "view.changedFiles.state", "view.changedFiles.path" };
        int[] widths = { 180, 60, 700 };
        for (int index = 0; index < keys.length; index++) {
            TableColumn column = new TableColumn(table, SWT.LEFT);
            column.setText(UiMessages.text(keys[index]));
            column.setWidth(widths[index]);
        }
        table.addListener(SWT.SetData, event -> {
            TableItem item = (TableItem) event.item;
            int index = table.indexOf(item);
            if (index < 0 || index >= rows.size()) return;
            HistoricalChangeReference ref = rows.get(index);
            item.setText(new String[] { safeId(ref.turnId()),
                    new FileChangeRecord.File(ref.path(), ref.kind()).marker(),
                    ChangedFileNavigation.displayPath(ref.resolvedPath(), ref.cwd()) });
        });
        table.addListener(SWT.DefaultSelection, event -> compare());
        return area;
    }

    @Override protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, COMPARE, UiMessages.text("view.changes.compare"), false);
        createButton(parent, REVEAL, UiMessages.text("view.changes.reveal"), false);
        createButton(parent, IDialogConstants.CLOSE_ID, UiMessages.text("historyDetails.close"), true);
    }

    @Override protected void buttonPressed(int id) {
        if (id == COMPARE) compare();
        else if (id == REVEAL) {
            HistoricalChangeReference selected = selected();
            if (selected != null) ChangedFileNavigation.reveal(selected.resolvedPath(), getShell());
        } else close();
    }

    private void compare() {
        HistoricalChangeReference selected = selected();
        if (selected != null) HistoricalReviewUi.open(changes, service, selected, getShell());
    }

    private HistoricalChangeReference selected() {
        int index = table == null || table.isDisposed() ? -1 : table.getSelectionIndex();
        return index < 0 || index >= rows.size() ? null : rows.get(index);
    }

    private List<HistoricalChangeReference> loadRows() {
        if (closed) return List.of();
        changes.restoreTurnHistory(threadId, cwd);
        List<HistoricalChangeReference> local = snapshotRows();
        // A slow/disconnected history service must not hide changes already
        // collected from the run or restored from this workspace's saved index.
        if (!local.isEmpty()) scheduler.async(() -> {
            refreshRows();
        }, null);
        if (service != null && service.isConnected()) {
            try {
                if (!HistoricalReviewUi.loadHistory(changes, service, threadId, cwd, () -> closed)) return List.of();
            } catch (RuntimeException error) {
                if (snapshotRows().isEmpty()) throw error;
                partial = true;
                CodexPlugin.logError("Showing locally available change history for " + threadId, error);
            }
        } else partial = true;
        return snapshotRows();
    }

    private void showRows(List<HistoricalChangeReference> loaded) {
        if (rows.equals(loaded)) return;
        HistoricalChangeReference selected = selected();
        int oldTop = table.getTopIndex();
        HistoricalChangeReference top = oldTop < rows.size() ? rows.get(oldTop) : null;
        rows = loaded;
        table.setItemCount(rows.size());
        table.clearAll();
        int selection = rowIndex(selected);
        if (selection >= 0) table.setSelection(selection);
        else table.deselectAll();
        int topIndex = rowIndex(top);
        if (!rows.isEmpty()) table.setTopIndex(topIndex >= 0 ? topIndex : Math.min(oldTop, rows.size() - 1));
    }

    private int rowIndex(HistoricalChangeReference target) {
        if (target == null) return -1;
        for (int index = 0; index < rows.size(); index++) {
            HistoricalChangeReference row = rows.get(index);
            if (Objects.equals(target.threadId(), row.threadId())
                    && Objects.equals(target.turnId(), row.turnId())
                    && Objects.equals(target.itemId(), row.itemId())
                    && Objects.equals(target.resolvedPath(), row.resolvedPath())) return index;
        }
        return -1;
    }

    private List<HistoricalChangeReference> snapshotRows() {
        ArrayList<HistoricalChangeReference> loaded = new ArrayList<>();
        for (Map.Entry<String, FileChangeRecord> turn : changes.turnSummaries(threadId).entrySet()) {
            if (closed) return List.of();
            if (filterTurn != null && !filterTurn.equals(turn.getKey())) continue;
            for (FileChangeRecord.File file : turn.getValue().files()) {
                try { loaded.add(changes.reference(threadId, turn.getKey(), TurnFileChanges.SUMMARY_ID, file, cwd)); }
                catch (java.nio.file.InvalidPathException ignored) { }
            }
        }
        return List.copyOf(loaded);
    }

    private static String safeId(String id) { return id == null ? "" : id; }

    @Override public boolean close() { closed = true; return super.close(); }
}
