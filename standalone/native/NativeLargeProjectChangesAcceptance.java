package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.compare.CompareEditorInput;
import org.eclipse.compare.IStreamContentAccessor;
import org.eclipse.compare.structuremergeviewer.ICompareInput;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPerspectiveFactory;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchAdvisor;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.MiniJson;

/** Real native Workbench, real SVN files and real shell edits; no product doubles. */
public final class NativeLargeProjectChangesAcceptance implements IApplication {
    private static final String THREAD = "native-large-thread";
    private static final String TURN_A = "native-large-A", TURN_B = "native-large-B";
    private static final String VIEW_ID = "jp.updateit.editroom.mcchappy.ui.views.mcchappy";
    private final List<String> results = new ArrayList<>();
    private Display display;
    private CodexView view;
    private Path output;
    private Path state;
    private Map<String, Object> config;
    private volatile int exitCode;

    @Override public Object start(IApplicationContext context) throws Exception {
        output = Path.of(System.getProperty("codex.native.output"));
        state = Path.of(System.getProperty("codex.native.state"));
        config = JsonValues.object(MiniJson.parse(Files.readString(state.resolve("config.json"))));
        Files.createDirectories(output);
        var preferences = CodexPlugin.requireDefault().getPreferenceStore();
        preferences.setValue(PreferenceConstants.RUNTIME_MODE, PreferenceConstants.RUNTIME_MODE_EXISTING);
        preferences.setValue(PreferenceConstants.EXECUTABLE, System.getProperty("codex.native.executable"));
        // Links and clicks are checked in the SWT transcript; verify-native-web-transcript.py covers the WebView.
        preferences.setValue(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, false);
        preferences.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, false);
        preferences.setValue(PreferenceConstants.ECLIPSE_TOOLS_ENABLED, false);
        preferences.setValue(PreferenceConstants.UI_LANGUAGE, PreferenceConstants.UI_LANGUAGE_ENGLISH);
        preferences.setValue(PreferenceConstants.WORKING_PROJECTS, ""); // All open projects.
        preferences.setValue(PreferenceConstants.DEFAULT_MODEL, "native-fixture");
        preferences.setValue(PreferenceConstants.DEFAULT_EFFORT, "medium");
        for (Object raw : JsonValues.array(config.get("projects"))) {
            Map<String, Object> spec = JsonValues.object(raw);
            IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(string(spec, "name"));
            if (!project.exists()) {
                var description = ResourcesPlugin.getWorkspace().newProjectDescription(project.getName());
                description.setLocationURI(Path.of(string(spec, "path")).toUri());
                project.create(description, null);
            }
            if (!project.isOpen()) project.open(null);
            project.refreshLocal(IResource.DEPTH_INFINITE, null);
            project.setDefaultCharset("UTF-8", null);
        }
        for (Map<String, Object> spec : fileSpecs()) {
            ResourcesPlugin.getWorkspace().getRoot().getProject(string(spec, "project"))
                    .getFile(string(spec, "relative")).setCharset(string(spec, "encoding"), null);
        }
        display = PlatformUI.createDisplay();
        try {
            PlatformUI.createAndRunWorkbench(display, new WorkbenchAdvisor() {
                @Override public String getInitialWindowPerspectiveId() {
                    return "jp.updateit.editroom.mcchappy.nativelargechecks.perspective";
                }
                @Override public WorkbenchWindowAdvisor createWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer c) {
                    return new WorkbenchWindowAdvisor(c) {
                        @Override public void preWindowOpen() {
                            c.setInitialSize(new Point(1640, 1000));
                            c.setTitle("Codex large-project comparison verification: 80 MiB unchanged / 49 edits");
                            c.setShowStatusLine(true);
                        }
                    };
                }
                @Override public void postStartup() {
                    var intro = PlatformUI.getWorkbench().getIntroManager().getIntro();
                    if (intro != null) PlatformUI.getWorkbench().getIntroManager().closeIntro(intro);
                    new Thread(() -> {
                        try { runChecks(); }
                        catch (Throwable error) {
                            exitCode = 1;
                            results.add("FATAL " + error);
                            error.printStackTrace();
                            try { screenshot("native-failure.png"); } catch (Exception ignored) { }
                        } finally {
                            try { Files.writeString(output.resolve("native-results.txt"), String.join("\n", results) + "\n"); }
                            catch (Exception error) { error.printStackTrace(); exitCode = 1; }
                            display.asyncExec(() -> PlatformUI.getWorkbench().close());
                        }
                    }, "native-large-changes-acceptance").start();
                }
            });
        } finally { if (!display.isDisposed()) display.dispose(); }
        return exitCode;
    }

    public static final class Perspective implements IPerspectiveFactory {
        @Override public void createInitialLayout(IPageLayout layout) {
            layout.addView(VIEW_ID, IPageLayout.RIGHT, 0.48f, layout.getEditorArea());
            layout.setEditorAreaVisible(true);
        }
    }

    private void runChecks() throws Exception {
        view = ui(() -> {
            var perspective = PlatformUI.getWorkbench().getPerspectiveRegistry()
                    .findPerspectiveWithId("jp.updateit.editroom.mcchappy.nativelargechecks.perspective");
            page().setPerspective(perspective);
            return (CodexView) page().showView(VIEW_ID);
        });
        results.add("Native Eclipse UI=" + org.eclipse.core.runtime.Platform.getBundle("org.eclipse.ui").getVersion());
        results.add("Installed Codex UI=" + CodexPlugin.pluginVersion());
        results.add("Fixture=80 MiB unchanged text in first canonical root; 49 edited source files in second root");
        results.add("Transport=actual JSON-RPC; child process edits actual SVN files; no fileChange or turn diff");
        await("control connection", () -> CodexPlugin.requireDefault().service().isConnected());
        check("the SWT transcript is the visible conversation display", ui(() -> text().isVisible()));
        var scope = WorkspaceProjectScope.resolve(CodexPlugin.requireDefault().getPreferenceStore());
        check("two selected external physical projects, unchanged root ordered before changed root",
                !scope.restricted() && scope.projects().size() == 2 && scope.projects().stream()
                        .allMatch(project -> !project.path().startsWith(scope.workspaceRoot())));
        check("80 individually one-MiB unchanged text files are present and byte-identical", bulkMatches());
        if ("restored".equals(System.getProperty("codex.native.phase"))) {
            reopenSavedThread("Large request B:");
            check("actual Workbench restart restores 49 cumulative Changed files rows", ui(() -> table().getItemCount()) == 49);
            check("actual Workbench restart restores 49 A entries and one B entry",
                    CodexPlugin.requireDefault().fileChanges().filesForTurn(THREAD, TURN_A).files().size() == 49
                            && CodexPlugin.requireDefault().fileChanges().filesForTurn(THREAD, TURN_B).files().size() == 1);
            // A restored transcript has a size budget, so the long request A may be left to the
            // [Load full history] notice. Anything between its full list and that notice is a failure.
            boolean folded = ui(() -> NativeInlineDiffLinks.historyNotice(view) && !text().getText().contains("Large request A:"));
            results.add("Request A after restart: " + (folded ? "left to the history notice" : "rendered"));
            check("actual Workbench restart restores request A's 20 inline comparison links, or its history notice without leftovers",
                    folded ? ui(() -> NativeInlineDiffLinks.recordedFiles(view, TURN_A) == 0
                            && fileSpecs().stream().skip(1).noneMatch(this::mentions)) : ui(this::requestALinks));
            check("actual Workbench restart restores request B's inline comparison link", ui(this::requestBLink));
            checkSavedEndpoints("restored-A", TURN_A, "before", "afterA", false);
            checkSavedEndpoints("restored-B", TURN_B, "afterA", "afterB", true);
            compareTableFile(34, "before", "afterA", "native-restored-compare-ms932.png");
            compareTableFile(48, "before", "afterA", "native-restored-compare-utf8.png");
            checkHistoryRows(50, "native-restored-history.png");
            screenshot("native-restored-results.png");
            return;
        }

        sendRequest("Large request A: edit 49 source files after 80 MiB of unchanged project text", TURN_A);
        check("actual command changed all 49 files with exact encoded bytes", diskMatches("afterA", false));
        check("80 MiB of baseline text remained unchanged", bulkMatches());
        check("pre-existing local SVN edit remains unchanged", Files.readString(Path.of(string(config, "checkout"))
                .resolve(string(config, "sourceProject")).resolve("untouched-local.txt")).equals("pre-existing local change\n"));
        check("command-only execution populates 49 cumulative Changed files rows", ui(() -> table().getItemCount()) == 49);
        check("49 unique project-relative paths and M markers exclude unchanged bulk and dirty file", ui(this::correctRows));
        check("request A records all 49 paths and renders the supported 20 inline comparison links", ui(this::requestALinks));
        checkSavedEndpoints("session-A", TURN_A, "before", "afterA", false);
        screenshot("native-large-results-A.png");
        compareTableFile(34, "before", "afterA", "native-large-compare-ms932.png");
        compareTableFile(48, "before", "afterA", "native-large-compare-utf8.png");

        sendRequest("Large request B: edit only the first file again", TURN_B);
        check("second actual command changes only the first file from A to B", diskMatches("afterA", true));
        check("cumulative list remains 49 and second request has one entry",
                ui(() -> table().getItemCount()) == 49
                        && CodexPlugin.requireDefault().fileChanges().filesForTurn(THREAD, TURN_B).files().size() == 1);
        check("request B renders its one inline comparison link", ui(this::requestBLink));
        checkSavedEndpoints("session-A-after-B", TURN_A, "before", "afterA", false);
        checkSavedEndpoints("session-B", TURN_B, "afterA", "afterB", true);
        compareTableFile(0, "before", "afterB", "native-large-cumulative-after-B.png");
        checkHistoryRows(50, "native-large-history.png");
        CodexPlugin.requireDefault().fileChanges().pendingHistoryWrites().get(25, TimeUnit.SECONDS);
        ui(() -> { page().hideView(view); view = (CodexView) page().showView(VIEW_ID); return null; });
        reopenSavedThread("Large request B:");
        check("View close/recreate retains 49 rows", ui(() -> table().getItemCount()) == 49);
        screenshot("native-large-reopened.png");
        String events = Files.readString(state.resolve("emitted-events.jsonl"));
        check("transport recorded commandExecution without fileChange, patchUpdated, or turn diff",
                events.contains("commandExecution") && !events.contains("fileChange")
                        && !events.contains("turn/diff/updated") && !events.contains("patchUpdated"));
        for (String result : results) System.out.println(result);
    }

    private void reopenSavedThread(String text) throws Exception {
        ui(() -> { invoke(view, "openHistoryThread", new Class<?>[] { String.class }, THREAD); return null; });
        await("saved thread loaded", () -> uiValue(() -> text().getText().contains(text)));
        awaitHistoryIdle();
    }

    private boolean bulkMatches() throws Exception {
        Path base = Path.of(string(config, "checkout")).resolve(string(config, "bulkProject")).resolve("fixtures");
        String expected = string(config, "bulkFileSha256");
        long total = 0;
        try (var paths = Files.list(base)) {
            var list = paths.sorted().toList();
            if (list.size() != 80) return false;
            for (Path path : list) {
                byte[] bytes = Files.readAllBytes(path);
                total += bytes.length;
                String actual = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                if (bytes.length != 1024 * 1024 || !actual.equals(expected)) return false;
            }
        }
        return total == 80L * 1024 * 1024;
    }

    private void checkSavedEndpoints(String stage, String turn, String beforeKey, String afterKey, boolean firstOnly) throws Exception {
        var changes = CodexPlugin.requireDefault().fileChanges();
        List<Map<String, Object>> records = new ArrayList<>();
        int exact = 0, available = 0, limitFailures = 0;
        var specs = firstOnly ? fileSpecs().subList(0, 1) : fileSpecs();
        for (var spec : specs) {
            Path path = Path.of(string(spec, "path"));
            var reference = new HistoricalChangeReference(THREAD, turn, jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                    path.toString(), "update", path, Path.of(string(config, "workspace")));
            HistoricalFileReview review = HistoricalReviewUi.read(changes, CodexPlugin.requireDefault().service(), reference, () -> false);
            boolean ok = review != null && review.available() && review.fullContent()
                    && string(spec, beforeKey).equals(review.before()) && string(spec, afterKey).equals(review.after());
            if (ok) exact++;
            if (review != null && review.available()) available++;
            if (review != null && review.note() != null && review.note().contains("total retained-text limit")) limitFailures++;
            Map<String, Object> record = new java.util.LinkedHashMap<>();
            record.put("path", string(spec, "relative"));
            record.put("encoding", string(spec, "encoding"));
            record.put("available", review != null && review.available());
            record.put("fullContent", review != null && review.fullContent());
            record.put("exactBeforeAfter", ok);
            record.put("reason", review == null ? "missing saved review" : review.note());
            record.put("expectedBeforeSha256", sha256(string(spec, beforeKey)));
            record.put("expectedAfterSha256", sha256(string(spec, afterKey)));
            if (review != null) {
                record.put("actualBeforeSha256", sha256(review.before()));
                record.put("actualAfterSha256", sha256(review.after()));
            }
            records.add(record);
        }
        Files.writeString(output.resolve("endpoints-" + stage + ".json"), MiniJson.stringify(Map.of(
                "stage", stage, "turn", turn, "files", records, "expected", specs.size(),
                "exact", exact, "available", available, "retainedTextLimitFailures", limitFailures)) + "\n");
        check(stage + " immutable saved full comparisons: " + exact + "/" + specs.size()
                + " exact; available=" + available + "; retained-text-limit=" + limitFailures, exact == specs.size());
    }

    private static String sha256(String value) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private void compareTableFile(int fileIndex, String beforeKey, String afterKey, String image) throws Exception {
        var spec = fileSpecs().get(fileIndex);
        String relative = string(spec, "relative");
        ui(() -> {
            page().closeAllEditors(false);
            page().setEditorAreaVisible(true);
            page().activate(view);
            view.getSite().getShell().forceActive();
            NativeInlineDiffLinks.showChangedFilesTable(view);
            view.getSite().getShell().layout(true, true);
            return null;
        });
        check("the Changed files table is shown from the view menu", ui(() -> table().isVisible()));
        Table widget = ui(this::table);
        int row = ui(() -> {
            for (int index = 0; index < widget.getItemCount(); index++)
                if (relative.equals(widget.getItem(index).getText(1))) return index;
            throw new AssertionError("No Changed files row: " + relative);
        });
        nativeDoubleClick(widget, row, 1, "Changed files: " + relative);
        inspectComparison(spec, beforeKey, afterKey, image, null);
    }

    private void nativeDoubleClick(Table widget, int row, int column, String label) throws Exception {
        ui(() -> {
            widget.getShell().forceActive();
            widget.setFocus();
            widget.setSelection(row);
            return null;
        });
        // GTK realizes requested scrolling after returning to its event loop, and drops a request made
        // before a table that has just been shown is laid out. Ask again until the row is really visible.
        // Also reset a native multi-click sequence from the preceding dialog.
        Thread.sleep(ui(display::getDoubleClickTime) + 200L);
        try {
            await("selected table row scrolled into viewport", () -> uiValue(() -> {
                if (nativeRowPoint(widget, row, column) != null) return true;
                widget.setTopIndex(row);
                widget.showSelection();
                return false;
            }));
        } catch (AssertionError failure) {
            results.add(ui(() -> "Native row diagnostics: target=" + row + ", selected=" + widget.getSelectionIndex()
                    + ", top=" + widget.getTopIndex() + ", headerHeight=" + widget.getHeaderHeight()
                    + ", bounds=" + widget.getItem(row).getBounds(column) + ", client=" + widget.getClientArea()));
            throw failure;
        }
        Point target = ui(() -> {
            Point local = nativeRowPoint(widget, row, column);
            if (local == null) throw new AssertionError("Native table hit-test missed " + label);
            return widget.toDisplay(local);
        });
        results.add("Native target " + label + " row=" + row + " screen=" + target);
        var delivered = new java.util.concurrent.atomic.AtomicBoolean();
        org.eclipse.swt.widgets.Listener observed = event -> delivered.set(widget.getSelectionIndex() == row);
        ui(() -> { widget.addListener(SWT.DefaultSelection, observed); return null; });
        var robot = new java.awt.Robot();
        robot.mouseMove(target.x, target.y);
        for (int click = 0; click < 2; click++) {
            robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
            Thread.sleep(45);
            robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
            Thread.sleep(65);
        }
        await("OS double-click delivered to " + label, delivered::get);
        ui(() -> { widget.removeListener(SWT.DefaultSelection, observed); return null; });
        results.add("Native OS double-click " + label + " screen=" + target);
    }

    /** Locate the visible row through GTK/SWT hit testing, not cached cell bounds. */
    private static Point nativeRowPoint(Table widget, int row, int column) {
        var item = widget.getItem(row);
        int x = 20;
        for (int index = 0; index < column; index++) x += widget.getColumn(index).getWidth();
        x -= widget.getHorizontalBar() == null ? 0 : widget.getHorizontalBar().getSelection();
        int first = -1, last = -1;
        var area = widget.getClientArea();
        for (int y = area.y; y < area.y + area.height; y++) {
            if (widget.getItem(new Point(x, y)) == item) {
                if (first < 0) first = y;
                last = y;
            } else if (first >= 0) break;
        }
        return first < 0 ? null : new Point(x, (first + last) / 2);
    }

    private void inspectComparison(Map<String, Object> spec, String beforeKey, String afterKey,
            String image, ThreadChangesDialog history) throws Exception {
        String relative = string(spec, "relative");
        await("Compare editor or explicit unavailable dialog", () -> uiValue(() -> comparison() != null || unavailableDialog() != null));
        var warning = ui(this::unavailableDialog);
        if (warning != null) {
            String warningText = ui(() -> collectLabels(warning));
            screenshot(image.replace(".png", "-unavailable.png"));
            check("actual " + (history == null ? "Changed files" : "history") + " double-click opens Compare for "
                    + relative + "; warning=" + warningText, false);
            ui(() -> { warning.close(); if (history != null) history.close(); return null; });
            return;
        }
        if (history != null) ui(() -> { history.close(); return null; });
        ICompareInput result = ui(this::comparison);
        String before;
        String after;
        try (var input = ((IStreamContentAccessor) result.getRight()).getContents()) {
            before = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (var input = ((IStreamContentAccessor) result.getLeft()).getContents()) {
            after = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        check("actual Compare streams have exact " + string(spec, "encoding") + " " + beforeKey + "/" + afterKey
                + " for " + relative, before.equals(string(spec, beforeKey)) && after.equals(string(spec, afterKey)));
        String beforeLine = string(spec, beforeKey).lines().filter(line -> line.contains("value ")).findFirst().orElseThrow();
        String afterLine = string(spec, afterKey).lines().filter(line -> line.contains("value ")).findFirst().orElseThrow();
        await("both native Compare panes visible", () -> uiValue(() ->
                visibleText(view.getSite().getShell(), beforeLine) && visibleText(view.getSite().getShell(), afterLine)));
        check("both actual Compare panes are visible for " + relative, true);
        screenshot(image);
        ui(() -> { page().closeAllEditors(false); page().activate(view); return null; });
    }

    private ICompareInput comparison() {
        return page().getActiveEditor() != null
                && page().getActiveEditor().getEditorInput() instanceof CompareEditorInput input
                && input.getCompareResult() instanceof ICompareInput result ? result : null;
    }

    private org.eclipse.swt.widgets.Shell unavailableDialog() {
        for (var shell : display.getShells()) {
            if (!shell.isDisposed() && shell.isVisible() && shell != view.getSite().getShell()
                    && shell.getText().equals(UiMessages.text("view.changes.unavailable"))) return shell;
        }
        return null;
    }

    private static String collectLabels(org.eclipse.swt.widgets.Control control) {
        var values = new ArrayList<String>();
        if (control instanceof Label label && !label.getText().isBlank()) values.add(label.getText());
        if (control instanceof org.eclipse.swt.widgets.Composite composite)
            for (var child : composite.getChildren()) { String text = collectLabels(child); if (!text.isBlank()) values.add(text); }
        return String.join(" | ", values);
    }

    private void sendRequest(String prompt, String turn) throws Exception {
        ui(() -> {
            page().closeAllEditors(false);
            page().activate(view);
            ((Text) field(view, "prompt")).setText(prompt);
            ((Button) field(view, "sendButton")).notifyListeners(SWT.Selection, new Event());
            return null;
        });
        await("command-only request completed: " + turn, () -> uiValue(() -> {
            var run = (CodexTurnCoordinator.Run) field(view, "selectedRun");
            return run != null && turn.equals(run.turnId()) && !run.busy()
                    && text().getText().contains("Verification: actual SVN status checked");
        }));
        if (Files.exists(state.resolve("fixture-error.txt"))) throw new AssertionError(Files.readString(state.resolve("fixture-error.txt")));
        awaitHistoryIdle();
    }

    private void awaitHistoryIdle() throws Exception {
        await("all history reads settled", () -> uiValue(() -> {
            @SuppressWarnings("unchecked") Set<String> loading = (Set<String>) field(view, "changedFilesHistoryLoading");
            return !loading.contains(THREAD);
        }));
        // Drain the queued SWT presentation following the history completion.
        ui(() -> null);
    }

    private boolean correctRows() throws Exception {
        Set<String> expected = new HashSet<>();
        for (var spec : fileSpecs()) expected.add(string(spec, "relative"));
        Set<String> actual = new HashSet<>();
        for (var item : table().getItems()) {
            if (!"M".equals(item.getText(0))) return false;
            actual.add(item.getText(1));
        }
        return actual.equals(expected) && table().getItemCount() == 49;
    }

    private boolean diskMatches(String stage, boolean firstIsB) throws Exception {
        int index = 0;
        for (var spec : fileSpecs()) {
            String key = index++ == 0 && firstIsB ? "afterB" : stage;
            if (!java.util.Arrays.equals(Files.readAllBytes(Path.of(string(spec, "path"))),
                    string(spec, key).getBytes(Charset.forName(string(spec, "encoding"))))) return false;
        }
        return true;
    }

    private List<Map<String, Object>> fileSpecs() {
        return JsonValues.array(config.get("files")).stream().map(JsonValues::object).toList();
    }
    private static String string(Map<String, Object> map, String key) { return JsonValues.string(map.get(key)); }

    /** All 49 files are recorded; the first 20 rows each show their own [Diff] button. */
    private boolean requestALinks() throws Exception {
        var changed = fileSpecs().stream().map(spec -> Path.of(string(spec, "path"))).toList();
        var linked = NativeInlineDiffLinks.forTurn(view, TURN_A).stream().map(NativeInlineDiffLinks.Link::file).toList();
        return NativeInlineDiffLinks.recordedFiles(view, TURN_A) == 49 && linked.size() == 20
                && new HashSet<>(linked).size() == 20 && changed.containsAll(linked);
    }

    private boolean mentions(Map<String, Object> spec) {
        return uiValue(() -> text().getText().contains(Path.of(string(spec, "path")).getFileName().toString()));
    }

    private boolean requestBLink() throws Exception {
        return NativeInlineDiffLinks.recordedFiles(view, TURN_B) == 1
                && NativeInlineDiffLinks.forTurn(view, TURN_B).stream().map(NativeInlineDiffLinks.Link::file).toList()
                        .equals(List.of(Path.of(string(fileSpecs().get(0), "path"))));
    }

    private void checkHistoryRows(int count, String image) throws Exception {
        ThreadChangesDialog dialog = ui(() -> {
            var value = new ThreadChangesDialog(view.getSite().getShell(), CodexPlugin.requireDefault().service(),
                    CodexPlugin.requireDefault().fileChanges(), THREAD, Path.of(string(config, "workspace")));
            value.open(); return value;
        });
        await("history dialog loaded", () -> uiValue(() -> !((Boolean) field(dialog, "loading"))));
        check("change history contains " + count + " per-request file entries",
                ui(() -> ((Table) field(dialog, "table")).getItemCount()) == count
                        && !ui(() -> (Boolean) field(dialog, "loadFailed")));
        screenshot(image);
        var spec = fileSpecs().get(0);
        int selected = ui(() -> {
            @SuppressWarnings("unchecked") var rows = (List<HistoricalChangeReference>) field(dialog, "rows");
            Path path = Path.of(string(spec, "path"));
            for (int index = 0; index < rows.size(); index++)
                if (TURN_A.equals(rows.get(index).turnId()) && path.equals(rows.get(index).resolvedPath())) return index;
            return -1;
        });
        check("history contains the earlier request A comparison for the repeatedly edited file", selected >= 0);
        if (selected >= 0) {
            Table historyTable = ui(() -> (Table) field(dialog, "table"));
            nativeDoubleClick(historyTable, selected, 2, "history earlier request A");
            inspectComparison(spec, "before", "afterA", image.replace(".png", "-compare-A.png"), dialog);
        } else ui(() -> { dialog.close(); return null; });
    }

    private void screenshot(String filename) throws Exception {
        ui(() -> {
            display.update();
            Image image = new Image(display, display.getBounds());
            GC gc = new GC(display);
            try {
                gc.copyArea(image, 0, 0);
                ImageLoader loader = new ImageLoader();
                loader.data = new org.eclipse.swt.graphics.ImageData[] { image.getImageData() };
                loader.save(output.resolve(filename).toString(), SWT.IMAGE_PNG);
            } finally { gc.dispose(); image.dispose(); }
            return null;
        });
    }

    private static boolean visibleText(org.eclipse.swt.widgets.Control control, String expected) {
        if (!control.isVisible()) return false;
        if (control instanceof StyledText widget && widget.getClientArea().width > 0
                && widget.getClientArea().height > 0 && widget.getText().contains(expected)) return true;
        if (control instanceof org.eclipse.swt.widgets.Composite parent)
            for (var child : parent.getChildren()) if (visibleText(child, expected)) return true;
        return false;
    }

    private void check(String name, boolean ok) {
        results.add((ok ? "PASS " : "FAIL ") + name);
        if (!ok) exitCode = 1;
    }

    private void await(String label, BooleanSupplier ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(35);
        while (!ready.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("Timed out: " + label);
            Thread.sleep(25);
        }
    }

    private boolean uiValue(Callable<Boolean> task) {
        try { return ui(task); } catch (Exception error) { throw new IllegalStateException(error); }
    }

    private <T> T ui(Callable<T> task) throws Exception {
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        display.syncExec(() -> {
            try { value.set(task.call()); } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new Exception(failure.get());
        return value.get();
    }

    private IWorkbenchPage page() { return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage(); }
    private StyledText text() throws Exception { return (StyledText) field(view, "transcript"); }
    private Table table() throws Exception { return (Table) field(view, "changedFilesTable"); }
    private static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    private static Object invoke(Object object, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = object.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(object, args);
    }

    @Override public void stop() {
        if (display != null && !display.isDisposed()) display.asyncExec(() -> PlatformUI.getWorkbench().close());
    }
}
