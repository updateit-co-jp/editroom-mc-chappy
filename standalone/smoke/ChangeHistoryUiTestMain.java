package jp.updateit.editroom.mcchappy.ui;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.*;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.SWT;
import org.eclipse.compare.CompareUI;
import org.eclipse.compare.IStreamContentAccessor;
import org.eclipse.compare.ITypedElement;
import org.eclipse.compare.structuremergeviewer.DiffNode;
import org.eclipse.ui.*;
import org.eclipse.ui.part.IShowInTarget;
import org.eclipse.ui.part.ShowInContext;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;

/** Actual navigation and historical-loading code, exercised with explicit Eclipse API test doubles. */
public final class ChangeHistoryUiTestMain {
    private ChangeHistoryUiTestMain() { }
    public static void main(String[] args) throws Exception {
        navigation();
        historicalLookup();
        turnLookup();
        richerPagedOperation();
        cumulativeLookup();
        completeOperationIndex();
        virtualHistoryDialog();
        lateHistoryDialogRows();
        cachedReviewRepairsMetadata();
        activePrefixHistoryLookup();
        compareContents();
        ChangedViewHarness.verifySavedBackfill();
        System.out.println("HISTORY UI: RELATIVE PATHS, EXPLORER SELECTION, EXACT PAGED LOOKUP AND COMPLETE INDEX PASSED (STUBS)");
    }

    private static void navigation() throws Exception {
        Path base = Files.createTempDirectory("navigation-");
        Project project = new Project(base, "/Project");
        Root root = new Root(project);
        ResourcesPlugin.workspace = () -> root;
        ResourceFolder folder = new ResourceFolder("/Project/src");
        ResourceFile file = new ResourceFile(base.resolve("src/a.txt"), "src/a.txt", true, folder);
        root.files.put(file.location.toUri(), new IFile[] { file });
        root.containers.put(base.resolve("src").toUri(), new IContainer[] { folder });
        require("src/a.txt".equals(ChangedFileNavigation.displayPath(file.location, base.getParent())), "project root, not cwd, determines path");
        Path linkedLocation = base.resolveSibling("linked-outside.txt");
        ResourceFile linked = new ResourceFile(linkedLocation, "linked/a.txt", true, folder);
        root.files.put(linkedLocation.toUri(), new IFile[] { linked });
        require("linked/a.txt".equals(ChangedFileNavigation.displayPath(linkedLocation, base)), "linked resource keeps project-relative logical path");
        require("src/deleted.txt".equals(ChangedFileNavigation.displayPath(base.resolve("src/deleted.txt"), base.getParent())), "deleted path is relative to owning project");
        root.projects = new IProject[] { project, new Project(base.resolve("nested"), "/Nested") };
        require("file.txt".equals(ChangedFileNavigation.displayPath(base.resolve("nested/file.txt"), base)), "deepest containing project wins");
        ResourcesPlugin.workspace = null;
        require("src/a.txt".equals(ChangedFileNavigation.displayPath(file.location, base)), "cwd fallback outside running workspace");
        require("[external] outside.txt".equals(ChangedFileNavigation.relativePath(
                base.resolveSibling("outside.txt"), base)),
                "files outside the project must not be displayed as misleading ../ project-relative paths");
        ResourcesPlugin.workspace = () -> root;
        Workbench wb = new Workbench(); PlatformUI.workbench = wb;
        Shell shell = new Shell();
        for (String value : List.of("", "invalid", PreferenceConstants.EXPLORER_PROJECT)) {
            CodexPlugin.explorerTarget = value;
            wb.opened.clear(); wb.selected = null;
            ChangedFileNavigation.reveal(file.location, shell);
            require(wb.opened.equals(List.of(IPageLayout.ID_PROJECT_EXPLORER)) && wb.selected == file,
                    "Project Explorer is preferred even when JDT is installed: " + value);
        }
        wb.opened.clear(); wb.projectPresent = false;
        ChangedFileNavigation.reveal(file.location, shell);
        require(wb.opened.equals(List.of("org.eclipse.jdt.ui.PackageExplorer")), "fallback when Project Explorer is missing");
        wb.opened.clear(); wb.projectPresent = true; wb.selected = null;
        CodexPlugin.explorerTarget = PreferenceConstants.EXPLORER_PACKAGE;
        ChangedFileNavigation.reveal(file.location, shell);
        require(wb.opened.equals(List.of("org.eclipse.jdt.ui.PackageExplorer")) && wb.selected == file, "Package Explorer opens and selects the file");
        wb.opened.clear(); wb.packagePresent = false;
        ChangedFileNavigation.reveal(file.location, shell);
        require(wb.opened.equals(List.of(IPageLayout.ID_PROJECT_EXPLORER)), "Project Explorer fallback without JDT installation");
        wb.opened.clear(); wb.packagePresent = true; wb.packageAccept = false;
        ChangedFileNavigation.reveal(file.location, shell);
        require(wb.opened.size() == 2 && wb.opened.get(1).equals(IPageLayout.ID_PROJECT_EXPLORER), "rejecting Package Explorer falls back to generic explorer");
        wb.opened.clear(); wb.packageAccept = true;
        ChangedFileNavigation.reveal(base.resolve("src/deleted.txt"), shell);
        require(wb.selected == folder && MessageDialog.last.contains("parentSelected"), "deleted file selects nearest existing parent and explains fallback");
        wb.selected = null; wb.opened.clear();
        ChangedFileNavigation.reveal(base.resolveSibling("unregistered/no-file.txt"), shell);
        require(wb.selected == null && wb.opened.isEmpty() && MessageDialog.last.contains("outsideWorkspace"), "external file is not silently imported");
        ResourcesPlugin.workspace = null; PlatformUI.workbench = null;
    }

    private static void historicalLookup() throws Exception {
        Path cwd = Files.createTempDirectory("operation-lookup-");
        Files.writeString(cwd.resolve("same.txt"), "UNRELATED CURRENT CONTENT\n");
        FileChangeSupport changes = new FileChangeSupport();
        var ref = changes.reference("original-thread", "turn-2", "shared-item", new FileChangeRecord.File("same.txt", "update"), cwd);
        changes.setThreadCwd("original-thread", cwd.resolve("later-cwd"));
        require(ref.cwd().equals(cwd) && ref.resolvedPath().equals(cwd.resolve("same.txt")), "reference binds cwd at link creation");
        CodexUiService service = new CodexUiService();
        service.pages = List.of(page("turn-1", item("shared-item", "old", "one", "same.txt"), "cursor"),
                page("turn-2", item("shared-item", "one", "two", "same.txt"), null));
        HistoricalFileReview review = HistoricalReviewUi.read(changes, service, ref, () -> false);
        require(review.available() && !review.fullContent() && review.before().contains("one") && review.after().contains("two"), "exact turn/item loaded across pages");
        require(!review.after().contains("CURRENT") && service.calls == 2 && "original-thread".equals(service.requestedThread), "lookup ignores current disk and current selection");
        require(changes.turnSummaries("original-thread").size() == 2,
                "successful lazy comparisons also backfill the changed-file history index");
        Files.delete(cwd.resolve("same.txt"));
        service.calls = 0;
        require(HistoricalReviewUi.read(changes, service, ref, () -> false).available(), "recorded patch works when file no longer exists");
        require(service.calls == 0 && HistoricalReviewUi.read(changes, null, ref, () -> false).available(),
                "loaded saved operation remains comparable offline without another server read");
        CodexUiService cancelled = new CodexUiService();
        require(!HistoricalReviewUi.read(changes, cancelled, ref, () -> true).available() && cancelled.calls == 0, "closed view cancels before server read");
        CodexUiService repeating = new CodexUiService();
        repeating.pages = List.of(page("other", item("different", "a", "b", "same.txt"), "repeat"));
        boolean rejected = false;
        try { HistoricalReviewUi.read(new FileChangeSupport(), repeating, ref, () -> false); }
        catch (IllegalStateException expected) { rejected = expected.getMessage().contains("cursor"); }
        require(rejected && repeating.calls == 2, "repeated cursor cannot create an infinite loader");
        CodexUiService failed = new CodexUiService();
        Map<String,Object> failure = new HashMap<>(item("shared-item", "a", "b", "same.txt")); failure.put("status", "failed");
        failed.pages = List.of(page("turn-2", failure, null));
        require(!HistoricalReviewUi.read(new FileChangeSupport(), failed, ref, () -> false).available(), "failed edits do not masquerade as applied changes");
        require(!HistoricalReviewUi.read(new FileChangeSupport(), null, ref, () -> false).available(), "offline/missing cache is explicit, never current-file fallback");
    }

    private static void turnLookup() throws Exception {
        Path cwd = Files.createTempDirectory("turn-lookup-");
        Files.writeString(cwd.resolve("same.txt"), "CURRENT-DISK-IS-NOT-HISTORY\n");
        FileChangeSupport changes = new FileChangeSupport();
        var ref = changes.reference("thread", "turn", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("same.txt", "update"), cwd);
        CodexUiService service = new CodexUiService();
        var first = item("first", "start", "middle", "same.txt");
        var last = item("last", "middle", "end", "same.txt");
        service.pages = List.of(page("turn", first, "next"),
                new ThreadDetailsPage(List.of(Map.of("id", "turn", "items", List.of(first, last))), null, true));
        HistoricalFileReview review = HistoricalReviewUi.read(changes, service, ref, () -> false);
        require(review.available() && review.before().contains("start\n") && review.after().contains("end\n")
                && !review.before().contains("middle\n") && !review.after().contains("CURRENT-DISK"),
                "full request lazy lookup composes every page and deduplicates replayed operations without reading current disk");
        require(service.calls == 2, "request lookup does not stop at first matching file operation");
        service.calls = 0;
        var missing = Map.of("id", "missing", "type", "fileChange", "status", "completed",
                "changes", List.of(Map.of("path", "same.txt", "kind", "update")));
        service.pages = List.of(new ThreadDetailsPage(List.of(Map.of("id", "turn", "items", List.of(first, missing, last))), null));
        require(!HistoricalReviewUi.read(new FileChangeSupport(), service, ref, () -> false).available(),
                "missing intermediate patch cannot be skipped in whole-request comparison");
    }

    private static void richerPagedOperation() throws Exception {
        Path cwd = Files.createTempDirectory("richer-page-");
        FileChangeSupport changes = new FileChangeSupport();
        var ref = changes.reference("thread", "turn", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("same.txt", "update"), cwd);
        CodexUiService service = new CodexUiService();
        service.pages = List.of(page("turn", item("edit", "other-before", "other-after", "other.txt"), "next"),
                page("turn", item("edit", "before", "after", "same.txt"), null));
        HistoricalFileReview review = HistoricalReviewUi.read(changes, service, ref, () -> false);
        require(review.available() && review.before().contains("before\n") && review.after().contains("after\n"),
                "a repeated operation on a later page may add the selected path and must not be skipped");
        require(changes.filesForTurn("thread", "turn").files().size() == 2,
                "the same merged operation repairs both comparison data and all filenames");
    }

    private static void cumulativeLookup() throws Exception {
        Path cwd = Files.createTempDirectory("cumulative-lookup-");
        Path path = cwd.resolve("same.txt");
        Files.writeString(path, "CURRENT-DISK-MUST-NOT-BE-COMPARED\n");
        FileChangeSupport changes = new FileChangeSupport();
        var later = item("edit-2", "middle", "end", "same.txt");
        changes.acceptHistoryTurns("thread", cwd, page("turn-2", later, null).turns());
        require(!HistoricalReviewUi.readThread(changes, null, "thread", path, cwd, () -> false).available(),
                "an offline latest-turn suffix cannot masquerade as a complete cumulative comparison");
        CodexUiService service = new CodexUiService();
        service.pages = List.of(page("turn-1", item("edit-1", "start", "middle", "same.txt"), "next"),
                page("turn-2", later, null));
        HistoricalFileReview review = HistoricalReviewUi.readThread(changes, service, "thread", path, cwd, () -> false);
        require(review.available() && review.before().contains("start\n") && review.after().contains("end\n")
                && !review.after().contains("CURRENT-DISK"), "cumulative comparison uses saved chronological changes, including older backfilled turns");
        require(new ArrayList<>(changes.turnSummaries("thread").keySet()).equals(List.of("turn-1", "turn-2")),
                "full history restores authoritative turn order behind a preexisting live cache");
        service.connected = false;
        require(HistoricalReviewUi.readThread(changes, service, "thread", path, cwd, () -> false).available(),
                "a complete known history remains comparable when disconnected");
    }

    private static void virtualHistoryDialog() throws Exception {
        Path cwd = Files.createTempDirectory("virtual-history-");
        FileChangeSupport changes = new FileChangeSupport();
        Map<String,Object> edit = item("edit", "before", "after", "same.txt");
        changes.acceptHistoryTurns("dialog-thread", cwd, page("turn", edit, null).turns());
        changes.completeHistoryLoad("dialog-thread");
        CodexUiService service = new CodexUiService();
        service.pending = new CompletableFuture<>();
        ThreadChangesDialog dialog = new ThreadChangesDialog(new Shell(), service, changes, "dialog-thread", cwd);
        dialog.create();
        var tableField = ThreadChangesDialog.class.getDeclaredField("table"); tableField.setAccessible(true);
        Table table = (Table) tableField.get(dialog);
        await(() -> table.getItemCount() == 1 && service.calls == 1,
                "known changes become visible while the history service is still pending");
        require(table.getItem(0).getText(0).equals("turn") && table.getItem(0).getText(1).equals("M")
                && table.getItem(0).getText(2).equals("same.txt"),
                "virtual SetData populates the actual turn, change marker and project-relative filename");
        int opened = CompareUI.opened;
        table.setSelection(0);
        table.notifyListeners(SWT.DefaultSelection, new Event());
        await(() -> CompareUI.opened > opened, "double-click on a real virtual row opens the compare editor");
        assertCompareContents((CodexCompareEditorInput) CompareUI.lastInput, "before\n", "after\n");
        service.pending.complete(page("turn", edit, null));
        await(() -> dialog.message != null && dialog.message.contains("view.changes.all"), "full history finishes painting");
        require(table.getSelectionIndex() == 0 && table.getItem(0).getText(2).equals("same.txt"),
                "history refresh preserves the selected row and its rendered filename");
        dialog.close();

        CodexUiService slow = new CodexUiService(); slow.pending = new CompletableFuture<>();
        AtomicBoolean cancelled = new AtomicBoolean();
        CompletableFuture<Boolean> loading = CompletableFuture.supplyAsync(() -> HistoricalReviewUi.loadHistory(
                changes, slow, "dialog-thread", cwd, cancelled::get));
        await(() -> slow.calls == 1, "second history read starts");
        cancelled.set(true);
        slow.pending.complete(page("late-turn", item("late-edit", "old", "new", "late.txt"), null));
        require(!loading.join() && !changes.turnSummaries("dialog-thread").containsKey("late-turn"),
                "cancelling a history dialog must not import its late page");
    }

    private static void lateHistoryDialogRows() throws Exception {
        Path cwd = Files.createTempDirectory("late-dialog-history-");
        FileChangeSupport changes = new FileChangeSupport();
        CodexUiService service = new CodexUiService();
        service.connected = false;
        ThreadChangesDialog dialog = new ThreadChangesDialog(new Shell(), service, changes, "live-dialog-thread", cwd);
        dialog.create();
        var tableField = ThreadChangesDialog.class.getDeclaredField("table"); tableField.setAccessible(true);
        Table table = (Table) tableField.get(dialog);
        await(() -> dialog.message != null && dialog.message.contains("view.changes.partial"),
                "empty local history finishes its initial load");
        require(table.getItemCount() == 0, "the request starts without known file changes");
        changes.acceptHistoryTurns("live-dialog-thread", cwd,
                page("later-turn", item("later-edit", "before", "after", "later.txt"), null).turns());
        Display.runTimers();
        await(() -> table.getItemCount() == 1,
                "an open empty history dialog must pick up a later completed change without reopening");
        require(table.getItem(0).getText(2).equals("later.txt") && service.calls == 0,
                "dialog refresh reads shared saved metadata without repeating history RPCs");
        table.setSelection(0);
        var showRows = ThreadChangesDialog.class.getDeclaredMethod("showRows", List.class); showRows.setAccessible(true);
        var older = changes.reference("live-dialog-thread", "older-turn", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("older.txt", "update"), cwd);
        var enriched = changes.reference("live-dialog-thread", "later-turn", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("later.txt", "add"), cwd);
        showRows.invoke(dialog, List.of(older, enriched));
        require(table.getSelectionIndex() == 1,
                "backfilled earlier turns and enriched A/D/M must preserve the selected request and path");
        require(table.getTopIndex() == 1,
                "backfilled rows must retain the previously visible file as the scroll anchor");
        showRows.invoke(dialog, List.of(older));
        require(table.getSelectionIndex() == -1, "removing a selection must not silently select another request");
        dialog.close();
        int count = table.getItemCount();
        Display.runTimers();
        require(table.getItemCount() == count && Display.pendingTimers() == 0,
                "closing a history dialog stops metadata refresh callbacks");
        System.out.println("OPEN HISTORY LATE ROWS / SELECTION / SCROLL / CLOSE REGRESSION PASSED");
    }

    private static void cachedReviewRepairsMetadata() throws Exception {
        for (String itemId : List.of("edit", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID)) {
            Path directory = Files.createTempDirectory("snapshot-without-index-");
            Path path = directory.resolve("saved.txt");
            HistoricalReviewStore store = new HistoricalReviewStore(); store.setDirectory(directory);
            HistoricalFileReview expected = new HistoricalFileReview("before\n", "after\n", true, true, "saved");
            store.put(HistoricalReviewStore.key("cached-thread", "cached-turn", itemId, path.toString()), expected);
            store.pendingWrites().join();
            FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
            var ref = changes.reference("cached-thread", "cached-turn", itemId,
                    new FileChangeRecord.File(path.toString(), "update"), directory);
            HistoricalFileReview review = HistoricalReviewUi.read(changes, null, ref, () -> false);
            require(review != null && review.available() && review.before().equals("before\n")
                    && review.after().equals("after\n"), "a cached comparison works with a missing local turn index");
            require(changes.filesForTurn("cached-thread", "cached-turn").files().size() == 1,
                    "a successful cached comparison must restore its known filename into shared history metadata");
            require(HistoricalReviewUi.read(changes, null, ref, () -> false).equals(review),
                    "repairing metadata must preserve subsequent cached comparisons");
            changes.pendingHistoryWrites().join();
            FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
            restarted.restoreTurnHistory("cached-thread", directory);
            require(restarted.filesForTurn("cached-thread", "cached-turn").files().size() == 1,
                    "metadata repaired from a known comparison reference must survive restart");
            require(HistoricalReviewUi.read(restarted, null, ref, () -> false).equals(review),
                    "the repaired index must retain the exact cached before/after contents after restart");
            require(restarted.threadReview("cached-thread", path) == null,
                    "one repaired filename must not claim the thread's complete history sequence is known");
            CodexUiService service = new CodexUiService();
            service.pages = List.of(page("cached-turn", item("edit", "before", "after", "saved.txt"), null));
            HistoricalReviewUi.loadHistory(restarted, service, "cached-thread", directory, () -> false);
            var summaryRef = restarted.reference("cached-thread", "cached-turn", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                    new FileChangeRecord.File(path.toString(), "update"), directory);
            HistoricalFileReview complete = HistoricalReviewUi.read(restarted, null, summaryRef, () -> false);
            require(complete.available() && complete.before().contains("before\n") && complete.after().contains("after\n")
                    && restarted.filesForTurn("cached-thread", "cached-turn").files().size() == 1,
                    "later authoritative operations must remain comparable without replaying the restored summary as an edit");
        }
        System.out.println("CACHED COMPARISON METADATA REPAIR / RESTART / COMPLETE-SEQUENCE GUARD PASSED");
    }

    private static void activePrefixHistoryLookup() throws Exception {
        Path directory = Files.createTempDirectory("active-prefix-ui-");
        FileChangeSupport changes = new FileChangeSupport(); changes.setHistoryDirectory(directory);
        changes.startTurn("prefix-thread", "prefix-turn", directory);
        var first = item("first", "before", "middle", "same.txt");
        CodexUiService active = new CodexUiService();
        active.pages = List.of(new ThreadDetailsPage(List.of(Map.of("id", "prefix-turn", "status", "inProgress",
                "items", List.of(first))), null));
        HistoricalReviewUi.loadHistory(changes, active, "prefix-thread", directory, () -> false);
        changes.pendingHistoryWrites().join();
        FileChangeSupport restarted = new FileChangeSupport(); restarted.setHistoryDirectory(directory);
        var ref = restarted.reference("prefix-thread", "prefix-turn", jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                new FileChangeRecord.File("same.txt", "update"), directory);
        require(!HistoricalReviewUi.read(restarted, null, ref, () -> false).available()
                && restarted.filesForTurn("prefix-thread", "prefix-turn").files().size() == 1,
                "restored active-prefix metadata must stay visible without claiming a final request comparison");
        CodexUiService finished = new CodexUiService();
        finished.pages = List.of(new ThreadDetailsPage(List.of(Map.of("id", "prefix-turn", "status", "completed",
                "items", List.of(first, item("last", "middle", "after", "same.txt"),
                        item("late-file", "old-other", "new-other", "other.txt")))), null));
        HistoricalFileReview result = HistoricalReviewUi.read(restarted, finished, ref, () -> false);
        require(finished.calls == 1 && result.available() && result.before().contains("before\n")
                && result.after().contains("after\n") && !result.after().contains("middle\n")
                && restarted.filesForTurn("prefix-thread", "prefix-turn").files().size() == 2,
                "full-history comparison must replace a saved active prefix and enrich its file summary");
        restarted.pendingHistoryWrites().join();
        FileChangeSupport finalRestart = new FileChangeSupport(); finalRestart.setHistoryDirectory(directory);
        HistoricalFileReview saved = HistoricalReviewUi.read(finalRestart, null, ref, () -> false);
        require(saved.available() && saved.before().contains("before\n") && saved.after().contains("after\n"),
                "the terminal comparison persists the complete result instead of the earlier active prefix");
        System.out.println("ACTIVE PREFIX / LATE FULL-HISTORY UI COMPARISON / RESTART REGRESSION PASSED");
    }

    private static void compareContents() throws Exception {
        CodexCompareEditorInput input = new CodexCompareEditorInput("src/日本語.java", "変更前\r\n", "変更後\r\n",
                "Before", "After", "Saved change");
        DiffNode node = (DiffNode) input.prepareInput(null);
        require(new String(((IStreamContentAccessor) node.getLeft()).getContents().readAllBytes(), StandardCharsets.UTF_8)
                .equals("変更前\r\n"), "compare editor receives exact UTF-8 left contents including CRLF");
        require(new String(((IStreamContentAccessor) node.getRight()).getContents().readAllBytes(), StandardCharsets.UTF_8)
                .equals("変更後\r\n"), "compare editor receives exact UTF-8 right contents including CRLF");
        require(((ITypedElement) node.getLeft()).getType().equals("java")
                && !input.getCompareConfiguration().leftEditable && !input.getCompareConfiguration().rightEditable,
                "historical compare retains file type and read-only sides");
    }

    private static void assertCompareContents(CodexCompareEditorInput input, String before, String after) throws Exception {
        DiffNode node = (DiffNode) input.prepareInput(null);
        // Layout is After (left) / Before (right), per Eclipse's newer-left convention.
        String left = new String(((IStreamContentAccessor) node.getLeft()).getContents().readAllBytes(), StandardCharsets.UTF_8);
        String right = new String(((IStreamContentAccessor) node.getRight()).getContents().readAllBytes(), StandardCharsets.UTF_8);
        require(left.contains(after) && right.contains(before) && !left.equals(right),
                "actual compare input has distinct saved before/after contents");
    }

    private static void await(BooleanSupplier ready, String description) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        require(ready.getAsBoolean(), description);
    }

    @SuppressWarnings("unchecked")
    private static void completeOperationIndex() throws Exception {
        Path cwd = Files.createTempDirectory("operation-index-");
        FileChangeSupport changes = new FileChangeSupport();
        CodexUiService service = new CodexUiService();
        ArrayList<Map<String,Object>> files = new ArrayList<>();
        for (int i = 0; i < 125; i++) files.add(Map.of("path", "file-" + i + ".txt", "kind", "update"));
        Map<String,Object> first = Map.of("id", "edit-1", "type", "fileChange", "status", "completed", "changes", files);
        Map<String,Object> second = item("edit-2", "one", "two", "file-0.txt");
        service.pages = List.of(page("turn-1", first, "next"),
                new ThreadDetailsPage(List.of(Map.of("id", "turn-1", "items", List.of(first, second)),
                        Map.of("id", "turn-2", "items", List.of(second))), null, true));
        ThreadChangesDialog dialog = new ThreadChangesDialog(new Shell(), service, changes, "bound-thread", cwd);
        var load = ThreadChangesDialog.class.getDeclaredMethod("loadRows"); load.setAccessible(true);
        List<HistoricalChangeReference> rows = (List<HistoricalChangeReference>) load.invoke(dialog);
        require(rows.size() == 126, "125 unique files in the first request plus the same file in the second request");
        require(rows.get(0).itemId().equals(jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID) && rows.get(125).turnId().equals("turn-2"), "stable comparison identity is request-scoped");
        require(rows.stream().allMatch(r -> r.threadId().equals("bound-thread")), "all history actions remain bound to the dialog thread");
        service.calls = 0;
        ThreadChangesDialog filtered = new ThreadChangesDialog(new Shell(), service, changes, "bound-thread", cwd, "turn-2");
        List<HistoricalChangeReference> filteredRows = (List<HistoricalChangeReference>) load.invoke(filtered);
        require(filteredRows.size() == 1 && filteredRows.get(0).turnId().equals("turn-2"),
                "conversation show-all link opens only the owning request");
        service.connected = false;
        ThreadChangesDialog offline = new ThreadChangesDialog(new Shell(), service, changes, "bound-thread", cwd);
        require(((List<?>) load.invoke(offline)).size() == 126, "offline history keeps known filenames instead of an empty result");
        dialog.close();
        require(((List<?>) load.invoke(dialog)).isEmpty(), "closing full-history index cancels loading");
    }

    private static ThreadDetailsPage page(String turn, Map<String,Object> item, String cursor) {
        return new ThreadDetailsPage(List.of(Map.of("id", turn, "items", List.of(item))), cursor);
    }
    private static Map<String,Object> item(String id, String before, String after, String path) {
        return Map.of("id", id, "type", "fileChange", "status", "completed", "changes", List.of(Map.of(
                "path", path, "kind", Map.of("type", "update"), "diff", "@@ -1 +1 @@\n-" + before + "\n+" + after + "\n")));
    }
    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
    private record PortablePath(Path path) implements IPath { public java.io.File toFile() { return path.toFile(); } }
    private static class ResourceFolder implements IContainer {
        final String name;
        ResourceFolder(String name) { this.name = name; }
        @Override public IPath getFullPath() { return new PortablePath(Path.of(name)); }
    }
    private static final class Project extends ResourceFolder implements IProject {
        final Path location;
        Project(Path location, String name) { super(name); this.location = location; }
        @Override public IPath getLocation() { return new PortablePath(location); }
    }
    private static final class ResourceFile implements IFile {
        final Path location; final String relative; final boolean present; final IContainer parent;
        ResourceFile(Path location, String relative, boolean present, IContainer parent) {
            this.location = location; this.relative = relative; this.present = present; this.parent = parent;
        }
        @Override public IPath getFullPath() { return new PortablePath(Path.of("/Project/" + relative)); }
        @Override public IPath getLocation() { return new PortablePath(location); }
        @Override public IPath getProjectRelativePath() { return new PortablePath(Path.of(relative)); }
        @Override public boolean exists() { return present; }
        @Override public IContainer getParent() { return parent; }
    }
    private static final class Root implements IWorkspaceRoot {
        IProject[] projects;
        final Map<URI,IFile[]> files = new HashMap<>();
        final Map<URI,IContainer[]> containers = new HashMap<>();
        Root(IProject project) { projects = new IProject[] { project }; }
        @Override public IFile[] findFilesForLocationURI(URI uri) { return files.getOrDefault(uri, new IFile[0]); }
        @Override public IContainer[] findContainersForLocationURI(URI uri) { return containers.getOrDefault(uri, new IContainer[0]); }
        @Override public IProject[] getProjects() { return projects; }
    }
    private static final class Workbench implements IWorkbench {
        boolean projectPresent = true, packagePresent = true, packageAccept = true;
        Object selected;
        final List<String> opened = new ArrayList<>();
        @Override public IWorkbenchWindow getActiveWorkbenchWindow() {
            return () -> id -> { opened.add(id); return new Target(!id.equals("org.eclipse.jdt.ui.PackageExplorer") || packageAccept); };
        }
        @Override public org.eclipse.ui.views.IViewRegistry getViewRegistry() {
            return id -> (id.equals("org.eclipse.jdt.ui.PackageExplorer") ? packagePresent : projectPresent)
                    ? new Object() : null;
        }
        private final class Target implements IViewPart, IShowInTarget {
            private final boolean accepts;
            Target(boolean accepts) { this.accepts = accepts; }
            @Override public boolean show(ShowInContext context) {
                if (accepts) selected = context.getSelection().getFirstElement();
                return accepts;
            }
        }
    }
}
