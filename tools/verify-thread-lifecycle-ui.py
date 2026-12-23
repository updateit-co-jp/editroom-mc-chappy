#!/usr/bin/env python3
"""Semantic compilation of the real CodexView thread-maintenance methods.

The generated harness tests admission, async UI completion, archived/forked
navigation, and simultaneous-request rejection without requiring SWT. It is
not a PDE/Workbench integration test.
"""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
VIEW = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java'

def extract(source: str, signature: str) -> str:
    begin = source.index(signature)
    index = source.index('{', begin) + 1
    depth = 1
    state = 'code'
    while depth:
        pair = source[index:index + 2]
        character = source[index]
        if state == 'line':
            if character == '\n': state = 'code'
        elif state == 'block':
            if pair == '*/': state = 'code'; index += 1
        elif state in ('"', "'"):
            if character == '\\': index += 1
            elif character == state: state = 'code'
        elif pair == '//': state = 'line'; index += 1
        elif pair == '/*': state = 'block'; index += 1
        elif character in ('"', "'"): state = character
        elif character == '{': depth += 1
        elif character == '}': depth -= 1
        index += 1
    return source[begin:index]

source = VIEW.read_text(encoding='utf-8')
# Protect the non-harness paths that apply archived filtering and block turns.
for marker in (
    'service.threadHistory(filterCwd, cursor, HISTORY_PAGE_SIZE, archived)',
    'openHistoryThread(entry.id(), historyArchived())',
    'archivedReadOnlyThreadId = archived ? requestedThreadId : null;',
    'archivedThreadIds.contains(threadId)',
    'Archived threads are read-only. Restore with /unarchive before sending.',
    'turns.runningForThread(id)',
):
    if marker not in source:
        raise AssertionError('Thread lifecycle guard missing from production View: ' + marker)
signatures = [
    '    private boolean historyArchived() {',
    '    private String selectedHistoryId() {',
    '    private String currentOrSelectedHistoryId() {',
    '    private void renameSelectedHistory() {',
    '    private record ForkPointsRequest(',
    '    private void forkAtSelectedHistory() {',
    '    private boolean executeThreadOperation(String operation, String requestedId, String argument) {',
]
methods = '\n\n'.join(extract(source, signature) for signature in signatures)
header = r'''import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class LifecycleHarness {
    private final AtomicBoolean threadMaintenanceBusy = new AtomicBoolean();
    private final Set<String> archivedThreadIds = ConcurrentHashMap.newKeySet();
    private final ChildThreads childThreads = new ChildThreads();
    private static final class ChildThreads {
        private final List<String> forgotten = new ArrayList<>();
        void forgetArchived(String id) { forgotten.add(id); }
    }
    private final Map<String,String> renamedThreadTitles = new ConcurrentHashMap<>();
    private String archivedReadOnlyThreadId, threadId;
    private long displayEpoch;
    private String serviceTierOverride, status, lastError, lastOpen;
    private String savedModel, savedEffort;
    private ChatRenderer chatRenderer = new ChatRenderer();
    private int refreshed, createdNew;
    private boolean unavailableUi;
    private static final int HISTORY_FILTER_RECENT = 0, HISTORY_FILTER_ALL = 1, HISTORY_FILTER_ARCHIVED = 2;
    private Combo historyFilterCombo = new Combo();
    private Table historyTable = new Table();
    private CodexUiService service = new CodexUiService();
    private ForkPointsRequest pendingForkPoints;
    private CodexTurnCoordinator turns = new CodexTurnCoordinator();
    private Object currentProjectScope() { return new Object(); }
    private String selectedModel() { return "model-a"; }
    private String selectedEffort() { return "high"; }
    private void slashCommandError(String message) { lastError = message; }
    private void setStatus(String message) { status = message; }
    private void ui(Runnable runnable) { runnable.run(); }
    private void ui(Runnable runnable, Runnable unavailable) {
        if (unavailableUi) unavailable.run();
        else runnable.run();
    }
    private void refreshThreads() { refreshed++; }
    private void newThread() { createdNew++; threadId = null; displayEpoch++; }
    private void openHistoryThread(String id) { lastOpen = id; }
    private void rememberThreadSettings(String id, String model, String effort) {
        savedModel = model; savedEffort = effort;
    }
    private static Throwable unwrap(Throwable error) { return error; }
    private static String safeMessage(Throwable error) { return error.toString(); }
'''
footer = r'''
    static final class ChatRenderer { void appendSystem(String title, String content) { } }
    static final class UiMessages { static String text(String key) { return key; } }
    static final class ThreadForkPoints {
        record Point(String turnId, String preview) { }
    }
    static final class LabelProvider { }
    static final class ElementListSelectionDialog {
        Object[] elements;
        ElementListSelectionDialog(Object parent, LabelProvider labels) { }
        void setTitle(String title) { }
        void setMessage(String message) { }
        void setElements(Object[] values) { elements = values; }
        void setMultipleSelection(boolean enabled) { }
        int open() { return Window.OK; }
        Object getFirstResult() { return elements[0]; }
    }
    static final class Window { static final int OK = 0; }
    interface InputValidator { String validate(String value); }
    static final class InputDialog {
        InputDialog(Object shell, String title, String message, String prior, InputValidator validator) { }
        int open() { return Window.OK; }
        String getValue() { return "Renamed via dialog"; }
    }
    static final class Combo {
        int index, disposed;
        boolean isDisposed() { return disposed != 0; }
        int getSelectionIndex() { return index; }
        void select(int value) { index = value; }
    }
    static class Button {
        boolean checked, disposed;
        boolean isDisposed() { return disposed; }
        boolean getSelection() { return checked; }
        void setSelection(boolean selected) { checked = selected; }
    }
    static final class Table {
        int index = 0;
        TableItem item = new TableItem();
        boolean isDisposed() { return false; }
        int getSelectionIndex() { return index; }
        TableItem getItem(int ignored) { return item; }
        Object getShell() { return new Object(); }
    }
    static final class TableItem {
        Object value = new Entry("branch-1");
        Object getData() { return value; }
        String getText(int ignored) { return "Original"; }
    }
    record Entry(String id) { }
    static final class CodexTurnCoordinator {
        boolean busy;
        Run runningForThread(String id) { return busy ? new Run(id) : null; }
        record Run(String threadId) { }
    }
    record ThreadSnapshot(String id) { }
    static final class ExecutionSettingsPolicy {
        record Selection(String model, String reasoningEffort) { }
        static Selection requested(String model, String effort) { return new Selection(model, effort); }
    }
    static final class CodexPlugin {
        static void logError(String message, Throwable error) { }
    }
    static final class CodexUiService {
        String call;
        int forkReads;
        boolean connected = true;
        long generation;
        boolean isConnected() { return connected; }
        long connectionGeneration() { return generation; }
        CompletableFuture<List<ThreadForkPoints.Point>> forkPending;
        CompletableFuture<Map<String,Object>> pending;
        CompletableFuture<ThreadSnapshot> forkThread(String id) {
            call = "fork:" + id;
            return CompletableFuture.completedFuture(new ThreadSnapshot("forked"));
        }
        CompletableFuture<ThreadSnapshot> forkThread(String id, String lastTurnId) {
            call = "fork-at:" + id + ":" + lastTurnId;
            return CompletableFuture.completedFuture(new ThreadSnapshot("forked-at"));
        }
        CompletableFuture<List<ThreadForkPoints.Point>> forkPoints(String id) {
            call = "list-fork-points:" + id;
            forkReads++;
            if (forkPending != null) return forkPending;
            return CompletableFuture.completedFuture(List.of(new ThreadForkPoints.Point("turn-1", "Prompt")));
        }
        CompletableFuture<Map<String,Object>> archiveThread(String id) {
            call = "archive:" + id;
            return pending == null ? CompletableFuture.completedFuture(Map.of()) : pending;
        }
        CompletableFuture<Map<String,Object>> unarchiveThread(String id) {
            call = "unarchive:" + id;
            return CompletableFuture.completedFuture(Map.of());
        }
        CompletableFuture<Map<String,Object>> renameThread(String id, String title) {
            call = "rename:" + id + ":" + title;
            return CompletableFuture.completedFuture(Map.of());
        }
        CompletableFuture<Map<String,Object>> updateThreadApprovalMode(
                String id, String mode, Object scope) {
            call = "approvals:" + id + ":" + mode;
            return CompletableFuture.completedFuture(Map.of());
        }
        CompletableFuture<Map<String,Object>> updateThreadDefaults(
                String id, String model, String effort, String tier) {
            call = "defaults:" + id + ":" + model + ":" + effort + ":" + tier;
            return CompletableFuture.completedFuture(Map.of());
        }
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void forkPointReadsDoNotBlockOrOverwriteOtherViews() {
        var view = new LifecycleHarness();
        var first = new CompletableFuture<List<ThreadForkPoints.Point>>();
        view.service.forkPending = first;
        view.forkAtSelectedHistory();
        require(!view.threadMaintenanceBusy.get(), "read-only fork points blocked sending");
        view.forkAtSelectedHistory();
        require(view.service.forkReads == 1, "repeated click should reuse the pending read");
        require(view.executeThreadOperation("rename", "another-thread", "New name"),
                "read-only fork points blocked another history operation");

        view.displayEpoch++;
        view.setStatus("new conversation");
        first.completeExceptionally(new IllegalStateException("old read failed"));
        require("new conversation".equals(view.status), "old fork error overwrote new conversation");

        var points = List.of(new ThreadForkPoints.Point("turn-1", "Prompt"));
        view.service.forkPending = new CompletableFuture<>();
        view.forkAtSelectedHistory();
        view.service.generation++;
        view.service.forkPending.complete(points);
        require(view.lastOpen == null, "previous connection's points opened the dialog");

        view.service.forkPending = new CompletableFuture<>();
        view.forkAtSelectedHistory();
        view.historyTable.item.value = new Entry("branch-2");
        view.service.forkPending.complete(points);
        require(view.lastOpen == null, "previous row's points opened the dialog");

        view.service.forkPending = new CompletableFuture<>();
        view.forkAtSelectedHistory();
        view.turns.busy = true;
        view.service.forkPending.complete(points);
        require(view.lastOpen == null, "running thread must not fork");
        view.turns.busy = false;

        view.service.forkPending = new CompletableFuture<>();
        view.forkAtSelectedHistory();
        view.service.forkPending.complete(points);
        require("fork-at:branch-2:turn-1".equals(view.service.call),
                "current result must still fork at the selected turn");
    }

    public static void main(String[] args) {
        forkPointReadsDoNotBlockOrOverwriteOtherViews();
        LifecycleHarness view = new LifecycleHarness();
        view.threadId = "branch-1";
        view.turns.busy = true;
        require(!view.executeThreadOperation("archive", "branch-1", null),
                "must reject mutation of running thread");
        require(view.service.call == null, "running mutation emitted RPC");
        view.turns.busy = false;
        view.service.pending = new CompletableFuture<>();
        require(view.executeThreadOperation("archive", "branch-1", null),
                "archive must begin for idle thread");
        require(!view.executeThreadOperation("fork", "branch-1", null),
                "maintenance must be single-flight");
        view.service.pending.complete(Map.of());
        require(view.archivedThreadIds.contains("branch-1") && view.createdNew == 1,
                "archiving selected thread must detach only this View");
        require(view.childThreads.forgotten.isEmpty(), "archive must not clear the restored-child marker");
        require(!view.threadMaintenanceBusy.get(), "maintenance lock leaked");
        view.historyFilterCombo.select(HISTORY_FILTER_ARCHIVED);
        require(!view.executeThreadOperation("fork", "branch-1", null),
                "cannot fork archived thread");
        require(view.executeThreadOperation("unarchive", "branch-1", null),
                "restoring an archived thread must be possible");
        require(!view.archivedThreadIds.contains("branch-1"), "restore must clear read-only state");
        require(view.childThreads.forgotten.equals(List.of("branch-1")),
                "restoring must forget the archive marker for only the resumed child");
        view.historyFilterCombo.select(HISTORY_FILTER_RECENT);
        require(view.executeThreadOperation("fork", "branch-1", null), "fork must succeed");
        require("forked".equals(view.lastOpen), "fork must navigate to new thread");
        require(!view.executeThreadOperation("fork-at", "branch-1", ""),
                "fork-at must reject absent IDs");
        require(view.executeThreadOperation("fork-at", "branch-1", "turn-1"),
                "fork-at must accept explicit completed turn IDs");
        require("fork-at:branch-1:turn-1".equals(view.service.call)
                && "forked-at".equals(view.lastOpen),
                "fork-at must forward lastTurnId and open the branch");
        view.forkAtSelectedHistory();
        require("fork-at:branch-1:turn-1".equals(view.service.call),
                "GUI fork-at must use the selected turn and thread");
        require(view.executeThreadOperation("rename", "branch-1", "Custom"), "rename must succeed");
        require("Custom".equals(view.renamedThreadTitles.get("branch-1")), "rename was not saved in the view");
        require(view.executeThreadOperation("save-settings", "branch-1", null), "save settings must succeed");
        require("defaults:branch-1:model-a:high:null".equals(view.service.call),
                "standard service tier must be sent as explicit null");
        require("model-a".equals(view.savedModel), "persisted defaults were not recorded");
        require(!view.executeThreadOperation("approvals", "branch-1", "danger-full-access"),
                "approval command must reject unrecognized policies");
        require(view.executeThreadOperation("approvals", "branch-1", "prompt"),
                "prompting mode should be accepted for an idle thread");
        require("approvals:branch-1:prompt".equals(view.service.call),
                "Eclipse profile approval policy update must reach service");
        require(view.executeThreadOperation("approvals", "branch-1", "no-escalation"),
                "no-escalation should be accepted for an idle thread");
        view.archivedThreadIds.add("branch-1");
        require(!view.executeThreadOperation("approvals", "branch-1", "prompt"),
                "archived thread must reject approval changes");
        view.archivedThreadIds.clear();
        view.turns.busy = true;
        require(!view.executeThreadOperation("approvals", "branch-1", "prompt"),
                "running thread must reject approval changes");
        view.turns.busy = false;
        require(!view.executeThreadOperation("rename", "branch-1", ""),
                "empty thread names must be rejected");
        view.unavailableUi = true;
        require(view.executeThreadOperation("rename", "branch-1", "View closing"),
                "pending maintenance should be schedulable on view shutdown");
        require(!view.threadMaintenanceBusy.get(),
                "disposed SWT View must release maintenance single-flight lock");
        System.out.println("THREAD MANAGEMENT UI LIFECYCLE REGRESSION PASSED");
    }
}
'''
with tempfile.TemporaryDirectory(prefix='codex-thread-lifecycle-') as tmp:
    java = Path(tmp) / 'LifecycleHarness.java'
    java.write_text(header + '\n' + methods + '\n' + footer, encoding='utf8')
    subprocess.run(['javac','--release','21','-encoding','UTF-8','-Xlint:all','-Werror',
                    '-d',tmp,str(java)],check=True)
    subprocess.run(['java','-cp',tmp,'LifecycleHarness'],check=True)
