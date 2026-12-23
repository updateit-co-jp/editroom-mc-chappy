package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/**
 * One modeless place for a thread's past requests: the request list, each
 * request's unabridged conversation, full-text search, operations and the recorded
 * changes per request or for the whole thread. History is indexed once off SWT;
 * the conversation lives in bounded disk pages and the diffs come from the
 * saved change history, never from the current file contents.
 */
final class ThreadHistoryDialog extends TitleAreaDialog {
    private static final int FULL_TEXT = 101, STOP = 102, RELOAD = 103;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM/dd HH:mm");

    /** Display row, newest first. ordinal is 0 for a request known only from saved changes. */
    private record Row(String turnId, int ordinal, String preview, String status, long startedAt,
            int files, int pages) { }

    private final String threadId;
    private final Path cwd;
    private final CodexUiService service;
    private final FileChangeSupport changes;
    private final SwtUiScheduler scheduler;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicInteger searchGeneration = new AtomicInteger();
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    // Running requests keep adding saved changes. Coalesce bursts into one UI
    // refresh; rows that did not change are not replaced, so selection stays put.
    private final Consumer<String> historyListener = this::historyChanged;
    private final String initialTurn;
    private final boolean initialChanges;
    private final boolean initialThreadMode;
    private volatile ThreadHistoryArchive archive;
    private volatile boolean closed;
    private boolean loading;
    private boolean complete;
    private boolean initialApplied;
    private String status = "";
    private List<Row> rows = List.of();
    private List<ThreadHistoryArchive.SearchHit> hits = List.of();
    private List<HistoricalChangeReference> files = List.of();
    private String shownTurn;
    private int pageIndex;
    private int shownPageCount;
    private int shownItemCount = -1;
    private List<ThreadHistoryArchive.ItemRef> shownItems = List.of();
    private long renderGeneration;
    private boolean shownDigest;

    private Text search;
    private Label searchStatus;
    private Table turns, hitTable, fileTable;
    private CTabFolder tabs;
    private CTabItem conversationTab, changesTab, activityTab;
    private StyledText activityText;
    private volatile ActivityPages activityPages;
    private final AtomicInteger activityGeneration = new AtomicInteger();
    private Label pageLabel, changesStatus;
    private Button previous, next, stop, reload, fold, replay;
    private Combo itemJump;
    private HistoryConversation body;
    private Combo mode;

    ThreadHistoryDialog(Shell parent, CodexUiService service, FileChangeSupport changes, String threadId, Path cwd) {
        this(parent, service, changes, threadId, cwd, null, false, false);
    }

    /**
     * @param turn request to select first, or null for the newest
     * @param showChanges open on the Changes tab instead of Conversation
     * @param threadMode compare all recorded changes instead of one request
     */
    ThreadHistoryDialog(Shell parent, CodexUiService service, FileChangeSupport changes, String threadId, Path cwd,
            String turn, boolean showChanges, boolean threadMode) {
        super(parent);
        this.service = service;
        this.changes = changes;
        this.threadId = threadId;
        this.cwd = cwd;
        this.initialTurn = turn;
        this.initialChanges = showChanges;
        this.initialThreadMode = threadMode;
        setShellStyle(SWT.SHELL_TRIM | SWT.RESIZE);
        setBlockOnOpen(false);
        scheduler = new SwtUiScheduler(parent.getDisplay(), () -> !closed);
    }

    @Override public void create() {
        super.create();
        getShell().setText(UiMessages.text("history.title"));
        setTitle(UiMessages.text("history.title"));
        setMessage(UiMessages.text("history.message"));
        changes.addHistoryListener(historyListener);
        // A parent Workbench shell can dispose this modeless shell without
        // going through JFace's close() path.
        getShell().addDisposeListener(event -> releaseHistory());
        load();
    }

    @Override protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        SashForm sash = new SashForm(area, SWT.HORIZONTAL);
        GridData data = new GridData(SWT.FILL, SWT.FILL, true, true);
        data.widthHint = 1_180;
        data.heightHint = 640;
        sash.setLayoutData(data);
        createRequestPane(sash);
        createDetailPane(sash);
        sash.setWeights(new int[] { 38, 62 });
        return area;
    }

    private void createRequestPane(Composite parent) {
        Composite pane = new Composite(parent, SWT.NONE);
        pane.setLayout(new GridLayout(2, false));
        search = new Text(pane, SWT.BORDER | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        search.setMessage(UiMessages.text("history.search.hint"));
        search.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        search.addListener(SWT.DefaultSelection, event -> {
            if (event.detail == SWT.ICON_CANCEL) clearSearch();
            else runSearch();
        });
        Button searchButton = new Button(pane, SWT.PUSH);
        searchButton.setText(UiMessages.text("history.search"));
        searchButton.addListener(SWT.Selection, event -> runSearch());

        turns = new Table(pane, SWT.VIRTUAL | SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
        turns.setHeaderVisible(true);
        turns.setLinesVisible(true);
        turns.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));
        String[] keys = { "history.turns.number", "history.turns.time", "history.turns.status",
                "history.turns.files", "history.turns.request" };
        int[] widths = { 44, 90, 60, 48, 300 };
        for (int index = 0; index < keys.length; index++) {
            TableColumn column = new TableColumn(turns, index == 3 ? SWT.RIGHT : SWT.LEFT);
            column.setText(UiMessages.text(keys[index]));
            column.setWidth(widths[index]);
        }
        turns.addListener(SWT.SetData, event -> {
            TableItem item = (TableItem) event.item;
            int index = turns.indexOf(item);
            if (index < 0 || index >= rows.size()) return;
            Row row = rows.get(index);
            item.setText(new String[] { row.ordinal() == 0 ? "" : Integer.toString(row.ordinal()),
                    time(row.startedAt()), statusText(row.status()), Integer.toString(row.files()),
                    row.preview().isEmpty() && row.pages() == 0 ? UiMessages.text("history.notLoaded") : row.preview() });
            item.setData(row.turnId());
        });
        turns.addListener(SWT.Selection, event -> selectTurn(selectedTurn(), 0, -1, 0));
        turns.addListener(SWT.DefaultSelection, event -> tabs.setSelection(changesTab));

        searchStatus = new Label(pane, SWT.NONE);
        searchStatus.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        hitTable = new Table(pane, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData hitData = new GridData(SWT.FILL, SWT.FILL, true, false, 2, 1);
        hitData.heightHint = 150;
        hitTable.setLayoutData(hitData);
        TableColumn hitTurn = new TableColumn(hitTable, SWT.LEFT);
        hitTurn.setWidth(44);
        TableColumn hitKind = new TableColumn(hitTable, SWT.LEFT);
        hitKind.setWidth(80);
        TableColumn hitText = new TableColumn(hitTable, SWT.LEFT);
        hitText.setWidth(500);
        hitTable.addListener(SWT.Selection, event -> openHit());
    }

    private void createDetailPane(Composite parent) {
        // A native TabFolder can crash the JVM on GTK while a Combo inside it
        // is created, whatever the order of setControl. Keep CTabFolder.
        tabs = new CTabFolder(parent, SWT.TOP | SWT.BORDER);
        Composite conversation = new Composite(tabs, SWT.NONE);
        conversationTab = new CTabItem(tabs, SWT.NONE);
        conversationTab.setText(UiMessages.text("history.tab.conversation"));
        conversationTab.setControl(conversation);
        // Unlike TabFolder, CTabFolder does not select its first tab.
        tabs.setSelection(conversationTab);
        conversation.setLayout(new GridLayout(1, false));
        // The item selector needs room for its label; do not compete with
        // the variable-width translated buttons on the next, wrapping line.
        itemJump = new Combo(conversation, SWT.READ_ONLY | SWT.DROP_DOWN);
        GridData jumpData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        jumpData.widthHint = 320;
        itemJump.setLayoutData(jumpData);
        itemJump.setToolTipText(UiMessages.text("history.items"));
        itemJump.addListener(SWT.Selection, event -> jumpToItem(itemJump.getSelectionIndex()));
        Composite toolbar = new Composite(conversation, SWT.NONE);
        toolbar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        RowLayout controls = new RowLayout(SWT.HORIZONTAL);
        controls.wrap = true;
        controls.center = true;
        controls.marginLeft = controls.marginRight = 0;
        controls.marginTop = controls.marginBottom = 0;
        controls.spacing = 5;
        toolbar.setLayout(controls);

        replay = new Button(toolbar, SWT.CHECK | SWT.WRAP);
        replay.setText(UiMessages.text("history.replay"));
        replay.setToolTipText(UiMessages.text("history.replay.tooltip"));
        replay.setSelection(true);
        replay.addListener(SWT.Selection, event -> changePresentation());
        fold = new Button(toolbar, SWT.CHECK);
        fold.setText(UiMessages.text("history.fold"));
        fold.setToolTipText(UiMessages.text("history.fold.tooltip"));
        fold.setSelection(true);
        fold.addListener(SWT.Selection, event -> {
            int item = itemJump.getSelectionIndex();
            if (item >= 0) jumpToItem(item);
            else selectTurn(shownTurn, 0, -1, 0);
        });
        Button original = new Button(toolbar, SWT.CHECK);
        original.setText(UiMessages.text("history.original"));
        original.setToolTipText(UiMessages.text("history.original.tooltip"));
        pageLabel = new Label(toolbar, SWT.NONE);
        previous = new Button(toolbar, SWT.PUSH);
        previous.setText(UiMessages.text("historyDetails.previous"));
        previous.addListener(SWT.Selection, event -> selectTurn(shownTurn, pageIndex - 1, -1, 0));
        next = new Button(toolbar, SWT.PUSH);
        next.setText(UiMessages.text("historyDetails.next"));
        next.addListener(SWT.Selection, event -> selectTurn(shownTurn, pageIndex + 1, -1, 0));
        body = new HistoryConversation(conversation, original);
        body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        Composite diff = new Composite(tabs, SWT.NONE);
        changesTab = new CTabItem(tabs, SWT.NONE);
        changesTab.setText(UiMessages.text("history.tab.changes"));
        changesTab.setControl(diff);
        diff.setLayout(new GridLayout(4, false));
        Label modeLabel = new Label(diff, SWT.NONE);
        modeLabel.setText(UiMessages.text("history.mode"));
        mode = new Combo(diff, SWT.READ_ONLY | SWT.DROP_DOWN);
        mode.setItems(new String[] { UiMessages.text("history.mode.turn"), UiMessages.text("history.mode.thread") });
        mode.select(initialThreadMode ? 1 : 0);
        mode.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        mode.addListener(SWT.Selection, event -> refreshFiles());
        Button compare = new Button(diff, SWT.PUSH);
        compare.setText(UiMessages.text("view.changes.compare"));
        compare.addListener(SWT.Selection, event -> compareSelected());
        Button reveal = new Button(diff, SWT.PUSH);
        reveal.setText(UiMessages.text("view.changes.reveal"));
        reveal.addListener(SWT.Selection, event -> {
            HistoricalChangeReference selected = selectedFile();
            if (selected != null) ChangedFileNavigation.reveal(selected.resolvedPath(), getShell());
        });
        changesStatus = new Label(diff, SWT.WRAP);
        changesStatus.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1));
        fileTable = new Table(diff, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
        fileTable.setHeaderVisible(true);
        fileTable.setLinesVisible(true);
        fileTable.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 4, 1));
        TableColumn state = new TableColumn(fileTable, SWT.CENTER);
        state.setText(UiMessages.text("view.changedFiles.state"));
        state.setWidth(56);
        TableColumn path = new TableColumn(fileTable, SWT.LEFT);
        path.setText(UiMessages.text("view.changedFiles.path"));
        path.setWidth(620);
        fileTable.addListener(SWT.DefaultSelection, event -> compareSelected());
        activityTab = new CTabItem(tabs, SWT.NONE);
        activityTab.setText(UiMessages.text("history.tab.activity"));
        activityText = new StyledText(tabs, SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL | SWT.BORDER);
        activityTab.setControl(activityText);
        tabs.addListener(SWT.Selection, event -> refreshActivity());
        if (initialChanges) tabs.setSelection(changesTab);
    }

    @Override protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, FULL_TEXT, UiMessages.text("history.fullText"), false);
        stop = createButton(parent, STOP, UiMessages.text("historyDetails.stop"), false);
        reload = createButton(parent, RELOAD, UiMessages.text("historyDetails.reload"), false);
        createButton(parent, IDialogConstants.CLOSE_ID, UiMessages.text("historyDetails.close"), true);
        updateButtons();
    }

    @Override protected void buttonPressed(int id) {
        switch (id) {
        case FULL_TEXT -> new ThreadDetailsDialog(getShell(), service, threadId, changes, cwd).open();
        case STOP -> {
            if (loading && cancelled.compareAndSet(false, true)) {
                status = UiMessages.text("historyDetails.stopping");
                setMessage(status);
                updateButtons();
            }
        }
        case RELOAD -> load();
        default -> close();
        }
    }

    /** One history read feeds both the conversation index and the saved change history. */
    private void load() {
        if (loading || closed) return;
        loading = true;
        complete = false;
        cancelled.set(false);
        ThreadHistoryArchive old = detachArchive();
        // Search hits and pending page reads are positions in the old archive.
        clearSearchResults();
        activityPages = null;
        refreshActivity();
        renderGeneration++;
        shownPageCount = 0;
        pageIndex = 0;
        refreshItems(null, null, false);
        body.setText(shownTurn == null ? "" : UiMessages.text("history.notLoaded"));
        updatePageControls(0);
        if (old != null) CompletableFuture.runAsync(() -> closeArchive(old));
        status = UiMessages.text("historyDetails.loading", threadId);
        setMessage(status);
        updateButtons();
        CompletableFuture.runAsync(() -> {
            if (closed) return;
            String result;
            boolean done = false;
            try {
                changes.restoreTurnHistory(threadId, cwd);
                if (closed) return;
                scheduler.async(this::refreshAll, null);
                long connection = service == null ? -1L : service.connectionGeneration();
                var activities = new ActivityPages(threadId,
                        () -> service != null && service.isConnected() && service.connectionGeneration() == connection,
                        () -> service.readThreadMetadata(threadId),
                        (cursor, items) -> service.readThreadDetailsPage(threadId, cursor, items).join());
                if (service == null || !service.isConnected()) {
                    result = UiMessages.text("history.offline");
                } else {
                    ThreadHistoryArchive pages = new ThreadHistoryArchive(true);
                    if (!publishArchive(pages)) {
                        closeArchive(pages);
                        return;
                    }
                    BooleanSupplier stopped = () -> closed || cancelled.get();
                    done = HistoricalReviewUi.loadHistory(changes, service, threadId, cwd,
                            stopped, page -> {
                                activities.prepare(page, stopped);
                                if (stopped.getAsBoolean()) return;
                                activities.index(page);
                                activityPages = activities;
                                try { pages.append(page, turn -> HistoryReplay.project(turn, page.itemPages(), activities)); }
                                catch (IOException error) { throw new UncheckedIOException(error); }
                                ThreadHistoryArchive.Progress progress = pages.progress();
                                scheduler.async(() -> {
                                    if (archive != pages || cancelled.get()) return;
                                    status = UiMessages.text("historyDetails.progress",
                                            progress.turnCount(), progress.pageCount());
                                    setMessage(status);
                                    refreshAll();
                                }, null);
                            });
                    result = UiMessages.text(done ? "historyDetails.complete" : "historyDetails.cancelled",
                            pages.progress().turnCount());
                }
            } catch (RuntimeException | IOException error) {
                if (closed) return;
                Throwable cause = error;
                while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                if (!cancelled.get()) CodexPlugin.logError("Unable to load thread history for " + threadId, error);
                result = UiMessages.text("historyDetails.failed", cause.getMessage() == null
                        ? cause.getClass().getSimpleName() : cause.getMessage());
            }
            String message = result;
            boolean finished = done;
            scheduler.async(() -> {
                loading = false;
                complete = finished;
                ThreadHistoryArchive partial = archive;
                status = !finished && cancelled.get()
                        ? UiMessages.text("historyDetails.cancelled", partial == null ? 0 : partial.progress().turnCount())
                        : message;
                setMessage(status);
                refreshAll();
                updateButtons();
            }, () -> loading = false);
        });
    }

    /** Called off SWT, possibly while the change history holds its lock; must not block. */
    private void historyChanged(String changedThread) {
        if (closed || !Objects.equals(threadId, changedThread) || !refreshQueued.compareAndSet(false, true)) return;
        scheduler.async(() -> {
            refreshQueued.set(false);
            refreshAll();
        }, () -> refreshQueued.set(false));
    }

    private void refreshAll() {
        refreshTurns();
        refreshFiles();
    }

    private ThreadHistoryArchive selectedArchive() {
        ThreadHistoryArchive pages = archive;
        return pages == null || replay.getSelection() ? pages : pages.original();
    }

    private void changePresentation() {
        // A match or pending worker from the other index must never surface a
        // diagnostic excerpt or use a CLI offset in an ordinary question.
        clearSearchResults();
        renderGeneration++;
        body.setText(UiMessages.text("history.pageLoading"));
        String turn = shownTurn;
        shownTurn = null;
        shownPageCount = 0;
        refreshTurns();
        if (turn != null) selectTurn(turn, 0, -1, 0);
        if (!search.getText().isBlank()) runSearch();
    }

    private void refreshTurns() {
        if (closed || turns == null || turns.isDisposed()) return;
        Map<String, FileChangeRecord> saved = changes.turnSummaries(threadId);
        LinkedHashMap<String, Row> merged = new LinkedHashMap<>();
        ThreadHistoryArchive source = selectedArchive();
        if (source != null) {
            for (ThreadHistoryArchive.TurnSummary turn : source.turns()) {
                FileChangeRecord record = saved.get(turn.turnId());
                merged.put(turn.turnId(), new Row(turn.turnId(), turn.ordinal(), turn.preview(), turn.status(),
                        turn.startedAtMillis(), record == null ? 0 : record.files().size(), turn.pageCount()));
            }
        }
        // Requests whose conversation is not loaded (offline, or still reading)
        // still show their locally saved changes.
        saved.forEach((turn, record) -> merged.putIfAbsent(turn,
                new Row(turn, 0, "", "", 0L, record.files().size(), 0)));
        ArrayList<Row> loaded = new ArrayList<>(merged.values());
        java.util.Collections.reverse(loaded);
        if (!loaded.equals(rows)) {
            String selected = selectedTurn();
            int top = turns.getTopIndex();
            String topTurn = top < rows.size() ? rows.get(top).turnId() : null;
            rows = List.copyOf(loaded);
            turns.setItemCount(rows.size());
            turns.clearAll();
            int selection = rowIndex(selected);
            if (selection >= 0) turns.setSelection(selection);
            int topIndex = rowIndex(topTurn);
            if (topIndex >= 0) turns.setTopIndex(topIndex);
        }
        if (rows.isEmpty() && complete) body.setText(UiMessages.text("history.empty"));
        applyInitialSelection();
        // The shown request may still be receiving item pages.
        ThreadHistoryArchive.TurnSummary shown = shownTurn == null || source == null ? null : source.turn(shownTurn);
        int available = pageCount(shown);
        if (shown != null && shown.itemCount() != shownItemCount) {
            refreshItems(source, shown, true);
            refreshActivity();
        }
        if (available != shownPageCount) {
            if (shownPageCount == 0) selectTurn(shownTurn, pageIndex, -1, 0);
            else {
                shownPageCount = available;
                updatePageControls(available);
            }
        }
    }

    private void applyInitialSelection() {
        if (initialApplied || rows.isEmpty()) return;
        String wanted = initialTurn != null ? initialTurn : rows.get(0).turnId();
        int index = rowIndex(wanted);
        // Wait for the requested turn while history is still arriving.
        if (index < 0 && loading && initialTurn != null) return;
        initialApplied = true;
        if (index < 0) index = 0;
        turns.setSelection(index);
        turns.showSelection();
        selectTurn(rows.get(index).turnId(), 0, -1, 0);
    }

    private void selectTurn(String turnId, int page, int highlight, int length) {
        if (turnId == null || body == null || body.isDisposed()) return;
        boolean turnChanged = !turnId.equals(shownTurn);
        int previousPage = pageIndex;
        shownTurn = turnId;
        int requestedPage = Math.max(0, page);
        if (!turnChanged && requestedPage != pageIndex && highlight < 0) {
            // This moves to a page, not to a hit or item on the old page.
            // Keep the results so the user can still reopen the same hit.
            itemJump.deselectAll();
            hitTable.deselectAll();
        }
        pageIndex = requestedPage;
        ThreadHistoryArchive source = selectedArchive();
        ThreadHistoryArchive.TurnSummary summary = source == null ? null : source.turn(turnId);
        if (turnChanged) {
            refreshFiles();
            refreshItems(source, summary, false);
            refreshActivity();
        }
        long generation = ++renderGeneration;
        boolean digest = folded();
        boolean digestChanged = shownDigest != digest;
        shownDigest = digest;
        int pages = pageCount(summary);
        shownPageCount = pages;
        if (pages == 0) {
            body.setText(UiMessages.text("history.notLoaded"));
            updatePageControls(0);
            return;
        }
        int index = Math.min(pageIndex, pages - 1);
        // The selection already refers to the new request/page. Don't leave
        // the old body visible or copyable while the worker reads it.
        if (turnChanged || previousPage != index || digestChanged) {
            body.setText(UiMessages.text("history.pageLoading"));
        }
        pageIndex = index;
        body.pageRequested();
        boolean formatted = length == 0 && !body.prefersOriginal()
                && tabs.getSelectionIndex() == tabs.indexOf(conversationTab);
        CompletableFuture.supplyAsync(() -> {
            try { return HistoryConversation.prepare(source.readConversation(turnId, index, digest), formatted); }
            catch (IOException error) { throw new UncheckedIOException(error); }
        }).whenComplete((content, error) -> scheduler.async(() -> {
            if (body.isDisposed() || generation != renderGeneration) return;
            if (error != null) {
                body.setText(UiMessages.text("historyDetails.failed", error.getMessage()));
            } else {
                body.showPage(content, highlight, length);
            }
            updatePageControls(pages);
        }, null));
    }

    // Keep only page addresses. Neither the CLI archive/search index nor the
    // workspace supplement becomes a second in-memory copy of the whole thread.
    static final class ActivityPages {
        private record Position(String cursor, boolean items) { }

        private final String thread;
        private final BooleanSupplier current;
        private final Supplier<CompletableFuture<ThreadSnapshot>> metadata;
        private final BiFunction<String, Boolean, ThreadDetailsPage> read;
        private final Map<String, List<Position>> positions = new LinkedHashMap<>();
        private String cursor;
        private ThreadSnapshot identity;
        private boolean metadataRequested;
        private TurnTimingStore timings;

        long elapsed(String turn) {
            if (timings == null) {
                timings = new TurnTimingStore(CodexPlugin.requireDefault().getStateLocation()
                        .append("turn-timings.properties").toFile().toPath());
            }
            return timings.get(thread, turn).orElse(-1L);
        }

        // Only the history writer calls prepare and restore. Resolve the
        // optional supplement identity once, before append takes its lock.
        void prepare(ThreadDetailsPage page, BooleanSupplier stopped) {
            if (metadataRequested || page.itemPages() || stopped.getAsBoolean()) return;
            for (var turn : page.turns()) {
                if (turn.get("id") instanceof String id && !id.isBlank() && HistoryReplay.canGroup(turn, false)) {
                    metadataRequested = true;
                    var result = readMetadata(stopped);
                    if (result != null && thread.equals(result.id()) && current.getAsBoolean()) identity = result;
                    return;
                }
            }
        }

        // Stop waiting locally. Do not close the shared connection or install
        // a callback that could change this or a replacement archive later.
        private ThreadSnapshot readMetadata(BooleanSupplier stopped) {
            if (stopped.getAsBoolean() || !current.getAsBoolean()
                    || !CodexPlugin.requireDefault().activityHistory().available()) return null;
            var pending = metadata.get();
            while (!stopped.getAsBoolean() && current.getAsBoolean()) {
                try {
                    return pending.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException waiting) {
                    // Recheck cancellation; the RPC owns its overall deadline.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return null;
                } catch (ExecutionException | CancellationException unavailable) {
                    return null;
                }
            }
            return null;
        }

        TurnActivityTracker.Archive restore(Map<String, Object> turn) {
            return CodexPlugin.requireDefault().activityHistory()
                    .restoreTurn(current.getAsBoolean() ? identity : null, turn);
        }

        ActivityPages(String thread, BooleanSupplier current, Supplier<CompletableFuture<ThreadSnapshot>> metadata,
                BiFunction<String, Boolean, ThreadDetailsPage> read) {
            this.thread = thread;
            this.current = current;
            this.metadata = metadata;
            this.read = read;
        }

        synchronized void index(ThreadDetailsPage page) {
            Position position = new Position(cursor, page.itemPages());
            for (var turn : page.turns()) {
                if (turn.get("id") instanceof String id && !id.isBlank()) {
                    var pages = positions.computeIfAbsent(id, ignored -> new ArrayList<>());
                    if (pages.isEmpty() || !position.equals(pages.getLast())) pages.add(position);
                }
            }
            cursor = page.nextCursor();
        }

        // Runs off SWT. A stale cursor, changed connection or missing turn is
        // not evidence of zero operations. Do not substitute a neighbouring turn.
        TurnActivityTracker.Archive load(String id, BooleanSupplier cancelled) {
            List<Position> pages;
            synchronized (this) { pages = List.copyOf(positions.getOrDefault(id, List.of())); }
            if (pages.isEmpty()) return null;
            var tracker = new TurnActivityTracker();
            var projection = new CodexView.ActivityItems(tracker);
            int itemNumber = 0;
            for (Position position : pages) {
                if (cancelled.getAsBoolean() || !current.getAsBoolean()) return null;
                var page = read.apply(position.cursor(), position.items());
                if (page.itemPages() != position.items() || cancelled.getAsBoolean()
                        || !current.getAsBoolean()) return null;
                var turn = page.turns().stream().filter(value -> id.equals(value.get("id"))).findFirst().orElse(null);
                if (turn == null) return null;
                if (!position.items()) {
                    if (pages.size() != 1) return null;
                    var snapshot = readMetadata(cancelled);
                    if (cancelled.getAsBoolean() || !current.getAsBoolean()
                            || snapshot != null && !thread.equals(snapshot.id())) return null;
                    return CodexPlugin.requireDefault().activityHistory().restoreTurn(snapshot, turn);
                }
                // Legacy item cursors can split a turn. Stream the selected
                // items into a single bounded tracker, not a list of raw pages.
                for (Object raw : JsonValues.array(turn.get("items"))) {
                    var item = JsonValues.object(raw);
                    if (!(item.get("id") instanceof String key) || key.isBlank()) {
                        item = new LinkedHashMap<>(item);
                        item.put("id", "legacy:" + itemNumber);
                    }
                    projection.item(item, true);
                    itemNumber++;
                }
            }
            return tracker.archive();
        }
    }

    private void refreshActivity() {
        int generation = activityGeneration.incrementAndGet();
        if (closed || activityText.isDisposed()) return;
        String turn = shownTurn;
        ActivityPages pages = activityPages;
        boolean selected = tabs.getSelectionIndex() == tabs.indexOf(activityTab);
        activityText.setText(!selected ? "" : pages == null || turn == null
                ? UiMessages.text("history.notLoaded") : UiMessages.text("history.activity.loading"));
        if (!selected || pages == null || turn == null) return;
        BooleanSupplier cancelledRead = () -> closed || generation != activityGeneration.get();
        // Keyboard selection can move across many requests in a single burst.
        scheduler.timer(120, () -> {
            if (cancelledRead.getAsBoolean()) return;
            CompletableFuture.supplyAsync(() -> formatActivity(pages.load(turn, cancelledRead)))
                    .whenComplete((text, failure) -> scheduler.async(() -> {
                        if (cancelledRead.getAsBoolean() || activityText.isDisposed() || pages != activityPages) return;
                        activityText.setText(failure == null && text != null
                                ? text : UiMessages.text("history.activity.unavailable"));
                    }, null));
        }, null);
    }

    static String formatActivity(TurnActivityTracker.Archive activity) {
        if (activity == null) return null;
        var rows = activity.snapshot().sections();
        if (rows.isEmpty()) return UiMessages.text("history.activity.empty");
        int count = activity.snapshot().operationCount();
        StringBuilder text = new StringBuilder(count == 0 ? UiMessages.text("activity.system")
                : UiMessages.text("history.activity.count", count));
        int number = 0;
        for (var row : rows) {
            text.append("\n\n");
            if (row.operation()) text.append(++number).append(". ");
            else text.append("• ");
            text.append(row.label()).append(": ");
            String detail = activity.details().getOrDefault(row.id(), "");
            if (!detail.startsWith(row.summary())) text.append(row.summary()).append(detail.isBlank() ? "" : "\n");
            text.append(detail);
        }
        return text.toString();
    }

    private boolean folded() {
        return fold != null && !fold.isDisposed() && fold.getSelection();
    }

    private int pageCount(ThreadHistoryArchive.TurnSummary summary) {
        if (summary == null) return 0;
        return folded() ? summary.digestPageCount() : summary.pageCount();
    }

    /** The item list follows the shown request, including items that arrive on later server pages. */
    private void refreshItems(ThreadHistoryArchive source, ThreadHistoryArchive.TurnSummary summary,
            boolean keepSelection) {
        if (itemJump == null || itemJump.isDisposed()) return;
        int selected = keepSelection ? itemJump.getSelectionIndex() : -1;
        shownItems = source == null || summary == null ? List.of() : source.items(summary.turnId());
        shownItemCount = summary == null ? -1 : summary.itemCount();
        String[] labels = new String[shownItems.size()];
        for (int index = 0; index < labels.length; index++) {
            ThreadHistoryArchive.ItemRef item = shownItems.get(index);
            labels[index] = (index + 1) + ". " + kindText(item.kind())
                    + (item.title().isEmpty() ? "" : ": " + item.title())
                    + (item.folded() ? " " + UiMessages.text("history.item.folded") : "");
        }
        itemJump.setItems(labels);
        itemJump.setEnabled(labels.length > 0);
        replay.setEnabled(source != null && source.progress().turnCount() != 0);
        fold.setEnabled(labels.length > 0);
        if (selected >= 0 && selected < labels.length) itemJump.select(selected);
    }

    private void jumpToItem(int index) {
        if (index < 0 || index >= shownItems.size() || shownTurn == null) return;
        ThreadHistoryArchive.ItemRef item = shownItems.get(index);
        boolean digest = folded();
        int page = digest ? item.digestPage() : item.page();
        int offset = digest ? item.digestOffset() : item.offset();
        if (page < 0) return;
        itemJump.select(index);
        selectTurn(shownTurn, page, offset, 0);
    }

    static String kindText(String kind) {
        return switch (kind == null ? "" : kind) {
        case "activity" -> UiMessages.text("history.tab.activity");
        case "userMessage", "agentMessage", "plan", "reasoning", "commandExecution", "fileChange",
                "mcpToolCall", "dynamicToolCall", "webSearch" -> UiMessages.text("history.kind." + kind);
        default -> kind == null || kind.isEmpty() ? "?" : kind;
        };
    }

    private void updatePageControls(int pages) {
        if (pageLabel == null || pageLabel.isDisposed()) return;
        String page = pages == 0 ? "" : UiMessages.text("history.page", pageIndex + 1, pages);
        if (!page.equals(pageLabel.getText())) {
            pageLabel.setText(page);
            pageLabel.requestLayout();
        }
        previous.setEnabled(pageIndex > 0);
        next.setEnabled(pageIndex + 1 < pages);
    }

    private void runSearch() {
        String query = search.getText();
        int generation = searchGeneration.incrementAndGet();
        ThreadHistoryArchive source = selectedArchive();
        hitTable.removeAll();
        hits = List.of();
        if (query == null || query.isBlank() || source == null) {
            searchStatus.setText(source == null && query != null && !query.isBlank()
                    ? UiMessages.text("history.offline") : "");
            return;
        }
        searchStatus.setText(UiMessages.text("history.search.running"));
        boolean partial = loading || !complete;
        CompletableFuture.supplyAsync(() -> {
            try { return source.search(query, () -> closed || generation != searchGeneration.get()); }
            catch (IOException error) { throw new UncheckedIOException(error); }
        }).whenComplete((result, error) -> scheduler.async(() -> {
            if (hitTable.isDisposed() || generation != searchGeneration.get()) return;
            if (error != null) {
                searchStatus.setText(UiMessages.text("history.search.failed", error.getMessage()));
                return;
            }
            if (result.cancelled()) return;
            hits = result.hits();
            for (ThreadHistoryArchive.SearchHit hit : hits) {
                TableItem item = new TableItem(hitTable, SWT.NONE);
                item.setText(new String[] { "#" + hit.ordinal(),
                        hit.item() < 0 ? "" : kindText(hit.itemKind()), hit.excerpt() });
            }
            String message = result.truncated() ? UiMessages.text("history.search.truncated", hits.size())
                    : partial ? UiMessages.text("history.search.partial", hits.size())
                    : hits.isEmpty() ? UiMessages.text("history.search.none")
                    : UiMessages.text("history.search.result", hits.size());
            if (partial && result.truncated()) message += " " + UiMessages.text("history.search.partial", hits.size());
            searchStatus.setText(message);
        }, null));
    }

    private void clearSearch() {
        search.setText("");
        clearSearchResults();
    }

    private void clearSearchResults() {
        searchGeneration.incrementAndGet();
        hits = List.of();
        hitTable.removeAll();
        searchStatus.setText("");
    }

    private void openHit() {
        int index = hitTable.getSelectionIndex();
        if (index < 0 || index >= hits.size()) return;
        ThreadHistoryArchive.SearchHit hit = hits.get(index);
        int row = rowIndex(hit.turnId());
        if (row >= 0) {
            turns.setSelection(row);
            turns.showSelection();
        }
        tabs.setSelection(conversationTab);
        refreshActivity();
        // Hit positions address the unabridged text; a folded digest may not contain the match.
        if (folded()) fold.setSelection(false);
        selectTurn(hit.turnId(), hit.page(), hit.offset(), hit.length());
        if (hit.item() >= 0 && hit.item() < itemJump.getItemCount()) itemJump.select(hit.item());
    }

    private void refreshFiles() {
        if (closed || fileTable == null || fileTable.isDisposed()) return;
        boolean threadMode = mode.getSelectionIndex() == 1;
        Map<String, FileChangeRecord> saved = changes.turnSummaries(threadId);
        LinkedHashMap<Path, HistoricalChangeReference> loaded = new LinkedHashMap<>();
        String message;
        if (threadMode) {
            // Latest operation wins for the marker; the comparison itself joins every saved request.
            saved.forEach((turn, record) -> addFiles(loaded, turn, record, true));
            message = loaded.isEmpty() ? UiMessages.text("history.changes.threadNone")
                    : complete ? UiMessages.text("history.changes.compareHint")
                    : UiMessages.text("history.changes.threadIncomplete");
        } else if (shownTurn == null) {
            message = UiMessages.text("history.changes.selectTurn");
        } else {
            addFiles(loaded, shownTurn, saved.get(shownTurn), false);
            message = loaded.isEmpty() ? UiMessages.text("history.changes.none")
                    : UiMessages.text("history.changes.compareHint");
        }
        String collection = changes.collectionStatus(threadId);
        if (collection != null && !collection.isBlank()) message += "\n" + collection;
        if (!message.equals(changesStatus.getText())) {
            changesStatus.setText(message);
            changesStatus.getParent().layout(true);
        }
        List<HistoricalChangeReference> updated = List.copyOf(loaded.values());
        if (updated.equals(files)) return;
        HistoricalChangeReference selected = selectedFile();
        files = updated;
        fileTable.removeAll();
        for (HistoricalChangeReference ref : files) {
            TableItem item = new TableItem(fileTable, SWT.NONE);
            item.setText(new String[] { new FileChangeRecord.File(ref.path(), ref.kind()).marker(),
                    ChangedFileNavigation.displayPath(ref.resolvedPath(), ref.cwd()) });
        }
        if (selected != null) {
            for (int index = 0; index < files.size(); index++) {
                if (Objects.equals(files.get(index).resolvedPath(), selected.resolvedPath())) {
                    fileTable.setSelection(index);
                    break;
                }
            }
        }
    }

    private void addFiles(Map<Path, HistoricalChangeReference> target, String turn, FileChangeRecord record,
            boolean replace) {
        if (record == null) return;
        for (FileChangeRecord.File file : record.files()) {
            try {
                HistoricalChangeReference ref = changes.reference(threadId, turn, TurnFileChanges.SUMMARY_ID, file, cwd);
                if (replace) target.remove(ref.resolvedPath());
                target.putIfAbsent(ref.resolvedPath(), ref);
            } catch (InvalidPathException ignored) {
                // Saved history may contain a path from another platform.
            }
        }
    }

    private void compareSelected() {
        HistoricalChangeReference selected = selectedFile();
        if (selected == null) return;
        if (mode.getSelectionIndex() == 1) {
            HistoricalReviewUi.openThread(changes, service, threadId, selected.resolvedPath(), selected.cwd(), getShell());
        } else {
            HistoricalReviewUi.open(changes, service, selected, getShell());
        }
    }

    private HistoricalChangeReference selectedFile() {
        int index = fileTable == null || fileTable.isDisposed() ? -1 : fileTable.getSelectionIndex();
        return index < 0 || index >= files.size() ? null : files.get(index);
    }

    private String selectedTurn() {
        int index = turns == null || turns.isDisposed() ? -1 : turns.getSelectionIndex();
        return index < 0 || index >= rows.size() ? null : rows.get(index).turnId();
    }

    private int rowIndex(String turnId) {
        if (turnId == null) return -1;
        for (int index = 0; index < rows.size(); index++) {
            if (turnId.equals(rows.get(index).turnId())) return index;
        }
        return -1;
    }

    private void updateButtons() {
        if (stop == null || stop.isDisposed()) return;
        stop.setEnabled(loading && !cancelled.get());
        reload.setEnabled(!loading);
    }

    private static String time(long millis) {
        if (millis <= 0) return "";
        return TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }

    private static String statusText(String status) {
        if (status == null || status.isBlank()) return "";
        return switch (status) {
        case "completed", "interrupted", "failed", "inProgress" -> UiMessages.text("history.status." + status);
        default -> status;
        };
    }

    @Override public boolean close() {
        releaseHistory();
        return super.close();
    }

    private void releaseHistory() {
        if (closed) return;
        closed = true;
        changes.removeHistoryListener(historyListener);
        cancelled.set(true);
        searchGeneration.incrementAndGet();
        renderGeneration++;
        ThreadHistoryArchive existing = detachArchive();
        if (existing != null) CompletableFuture.runAsync(() -> closeArchive(existing));
    }

    /** Publish from the worker only while the dialog can own the archive. */
    private synchronized boolean publishArchive(ThreadHistoryArchive pages) {
        if (closed) return false;
        archive = pages;
        return true;
    }

    private synchronized ThreadHistoryArchive detachArchive() {
        ThreadHistoryArchive existing = archive;
        archive = null;
        return existing;
    }

    private static void closeArchive(ThreadHistoryArchive archive) {
        try { archive.close(); }
        catch (IOException error) { CodexPlugin.logError("Unable to remove temporary history files", error); }
    }
}
