#!/usr/bin/env python3
"""Count table snapshots when real View methods append a history page."""
from pathlib import Path
import re
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
VIEW = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java'
extract = runpy.run_path(str(ROOT / 'tools/verify-new-thread-send.py'))['extract']

HARNESS = r"""
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

final class CodexView {
    static final int HISTORY_PAGE_SIZE = 20;
    long historyGeneration;
    boolean historyLoading, recent, archived;
    String historyNextCursor = "page-two";
    final Set<String> historyRequestedCursors = new HashSet<>();
    final Table historyTable = new Table();
    final Button historyLoadMoreButton = new Button();
    final Label historyStatus = new Label();
    final Set<String> archivedThreadIds = new HashSet<>();
    final Map<String, String> renamedThreadTitles = new HashMap<>();
    final CodexTurnCoordinator turns = new CodexTurnCoordinator();
    final CodexUiService service = new CodexUiService();
    final ThreadSettingsStore threadSettingsStore = new ThreadSettingsStore();
    final BlockingQueue<Runnable> uiQueue = new LinkedBlockingQueue<>();

    record Entry(String id, String title, long timestamp, String model, String reasoningEffort) { }
    record ThreadHistoryPage(List<Entry> entries, String nextCursor) { }
    static final class ThreadSettingsStore {
        final Thread owner = Thread.currentThread();
        Optional<String> get(String id) {
            if (Thread.currentThread() == owner) throw new AssertionError("history settings lookup on UI");
            return id.equals("x") ? Optional.of("local-model") : Optional.empty();
        }
    }
    static final class CodexTurnCoordinator {
        List<Entry> sessionHistory() { return List.of(entry("already-seen")); }
        record Run(String threadId) { }
    }
    static final class CodexUiService {
        ThreadHistoryPage page;
        CompletableFuture<ThreadHistoryPage> threadHistory(Path cwd, String cursor, int size, boolean archived) {
            return CompletableFuture.completedFuture(page);
        }
    }
    static final class SWT { static final int NONE = 0; }
    static final class Table {
        final List<TableItem> items = new ArrayList<>();
        int snapshots;
        void setRedraw(boolean enabled) { }
        void removeAll() { items.clear(); }
        int getItemCount() { return items.size(); }
        boolean isDisposed() { return false; }
        TableItem[] getItems() { snapshots++; return items.toArray(TableItem[]::new); }
    }
    static final class TableItem {
        Object data;
        TableItem(Table parent, int style) { parent.items.add(this); }
        String[] columns;
        void setText(String[] text) { columns = text; }
        void setData(Object value) { data = value; }
        Object getData() { return data; }
    }
    static final class Button {
        boolean enabled;
        boolean getEnabled() { return enabled; }
        void setEnabled(boolean value) { enabled = value; }
    }
    static final class Label { void setText(String value) { } }
    static final class UiMessages { static String text(String key, int count) { return key + count; } }
    static final class CodexPlugin { static void logError(String message, Throwable error) { } }

    boolean historyRecentOnly() { return recent; }
    boolean historyArchived() { return archived; }
    boolean isPendingChildThread(String id) { return id.equals("pending"); }
    void showRecentRunsInHistory() { }
    void repairLegacyTitle(Entry entry, TableItem item, long generation) { }
    void ui(Runnable call) { uiQueue.add(call); }
    void drainPage() throws Exception {
        Runnable callback = uiQueue.poll(5, TimeUnit.SECONDS);
        if (callback == null) throw new AssertionError("page did not complete");
        callback.run();
    }
    static Throwable unwrap(Throwable error) { return error; }
    static String safeMessage(Throwable error) { return error.getMessage(); }
    static String formatThreadSettings(String model, String effort) { return model; }
    static String formatThreadSettings(String saved) { return saved; }
    static String formatDate(long stamp) { return Long.toString(stamp); }
    static Entry entry(String id) { return new Entry(id, "Title " + id, Instant.now().getEpochSecond(), "m", null); }
    List<Object> rows() { return historyTable.items.stream().map(TableItem::getData).toList(); }
    static void require(boolean check, String reason) { if (!check) throw new AssertionError(reason); }

    public static void main(String[] args) throws Exception {
        var view = new CodexView();
        for (int index = 0; index < 400; index++) view.addHistoryEntry(entry("prior-" + index));
        var running = new CodexTurnCoordinator.Run("active");
        new TableItem(view.historyTable, SWT.NONE).setData(running);
        Entry x = entry("x");
        Entry y = entry("y");
        view.service.page = new ThreadHistoryPage(List.of(entry("prior-300"), entry("active"),
                x, entry("x"), entry("pending"), y), "page-three");
        view.loadThreadPage(false);
        require(view.rows().subList(400, view.rows().size()).equals(List.of(running, x, y)),
                "row order, live deduplication, pending-child filter");
        require(view.historyTable.items.get(401).columns[1].equals("local-model")
                && view.historyTable.items.get(402).columns[1].equals("m"),
                "saved settings should override only matching history rows");
        require(view.historyLoadMoreButton.getEnabled(), "must keep the next cursor");
        require(view.historyTable.snapshots == 1, "all-history table snapshots: " + view.historyTable.snapshots);

        var recentView = new CodexView();
        recentView.recent = true;
        recentView.archivedThreadIds.add("hidden");
        recentView.service.page = new ThreadHistoryPage(List.of(entry("already-seen"), x, entry("x"),
                entry("hidden"), entry("pending"), y), null);
        recentView.refreshThreads();
        recentView.drainPage();
        require(recentView.rows().stream().map(row -> ((Entry) row).id()).toList()
                .equals(List.of("already-seen", "x", "y")), "recent row order and exclusions");
        require(recentView.historyTable.snapshots == 1, "recent table snapshots: " + recentView.historyTable.snapshots);

        view.historyTable.snapshots = 0;
        view.service.page = new ThreadHistoryPage(List.of(), null);
        view.loadThreadPage(false);
        require(view.historyTable.snapshots == 0 && !view.historyLoadMoreButton.getEnabled(),
                "empty final page must not enumerate existing rows");
        var cycle = new CodexView();
        cycle.service.page = new ThreadHistoryPage(List.of(x), "page-three");
        cycle.loadThreadPage(false);
        require(cycle.historyLoadMoreButton.getEnabled(), "distinct continuation must stay enabled");
        cycle.service.page = new ThreadHistoryPage(List.of(y), "page-two");
        cycle.loadThreadPage(false);
        require(!cycle.historyLoadMoreButton.getEnabled(), "repeated cursor remains enabled");
        require(cycle.rows().equals(List.of(x, y)), "cycle must not discard returned rows");
        cycle.service.page = new ThreadHistoryPage(List.of(x), "page-two");
        cycle.loadThreadPage(true);
        require(cycle.historyLoadMoreButton.getEnabled(), "refresh must restart pagination");
        var empty = new CodexView();
        empty.service.page = new ThreadHistoryPage(List.of(), "new-cursor");
        empty.loadThreadPage(false);
        require(empty.historyLoadMoreButton.getEnabled(), "empty page with a new cursor may advance");
        System.out.println("HISTORY ROWS PAGINATION AND DEDUP PASSED");
    }

    // VIEW_METHODS
}
"""
source = VIEW.read_text(encoding='utf-8')
signatures = ['    private void refreshThreads() {', '    private void addHistoryEntry(',
              '    private void loadThreadPage(']
if '    private record HistoryPagePresentation(' in source:
    signatures.append('    private record HistoryPagePresentation(')
if '    private Set<String> visibleHistoryIds() {' in source:
    signatures.append('    private Set<String> visibleHistoryIds() {')
methods = '\n\n'.join(extract(source, signature) for signature in signatures)
with tempfile.TemporaryDirectory(prefix='codex-history-rows-') as tmp:
    java = Path(tmp) / 'CodexView.java'
    # Simulate returning to the UI event loop after each fixture page action,
    # including scenarios appended to this test by independent pagination fixes.
    fixture = re.sub(r'(\b\w+)\.loadThreadPage\((true|false)\);',
                     r'\1.loadThreadPage(\2); \1.drainPage();', HARNESS)
    java.write_text(fixture.replace('    // VIEW_METHODS', methods), encoding='utf-8')
    subprocess.run(['javac', '--release', '21', '-Xlint:all', '-Werror',
                    '-d', tmp, str(java)], check=True)
    subprocess.run(['java', '-cp', tmp, 'CodexView'], check=True)
