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
import org.eclipse.jface.viewers.IStructuredSelection;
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
public final class NativeShellChangesAcceptance implements IApplication {
    private static final String THREAD = "native-shell-thread";
    private static final String TURN_A = "native-shell-A", TURN_B = "native-shell-B";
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
                    return "jp.updateit.editroom.mcchappy.nativeshellchecks.perspective";
                }
                @Override public WorkbenchWindowAdvisor createWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer c) {
                    return new WorkbenchWindowAdvisor(c) {
                        @Override public void preWindowOpen() {
                            c.setInitialSize(new Point(1640, 1000));
                            c.setTitle("Codex command-only SVN change verification");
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
                    }, "native-shell-changes-acceptance").start();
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
                    .findPerspectiveWithId("jp.updateit.editroom.mcchappy.nativeshellchecks.perspective");
            page().setPerspective(perspective);
            return (CodexView) page().showView(VIEW_ID);
        });
        results.add("Native Eclipse UI=" + org.eclipse.core.runtime.Platform.getBundle("org.eclipse.ui").getVersion());
        results.add("Installed Codex UI=" + CodexPlugin.pluginVersion());
        results.add("Transport=actual service/JSON-RPC; real SVN child process; fileChange/turn diff deliberately absent");
        await("control connection", () -> CodexPlugin.requireDefault().service().isConnected());
        var scope = WorkspaceProjectScope.resolve(CodexPlugin.requireDefault().getPreferenceStore());
        check("All open projects includes two physical project roots outside the workspace",
                !scope.restricted() && scope.projects().size() == 2 && scope.projects().stream()
                        .allMatch(project -> !project.path().startsWith(scope.workspaceRoot())));
        if ("restored".equals(System.getProperty("codex.native.phase"))) {
            ui(() -> { invoke(view, "openHistoryThread", new Class<?>[] { String.class }, THREAD); return null; });
            await("restarted View loaded saved thread", () -> uiValue(() -> text().getText().contains("Shell request B:")));
            awaitHistoryIdle();
            check("actual Workbench restart restores six cumulative entries", ui(() -> table().getItemCount()) == 6);
            check("actual Workbench restart restores six A entries and one B entry",
                    CodexPlugin.requireDefault().fileChanges().filesForTurn(THREAD, TURN_A).files().size() == 6
                            && CodexPlugin.requireDefault().fileChanges().filesForTurn(THREAD, TURN_B).files().size() == 1);
            if (ui(() -> turnLinkCount(TURN_A)) == 6) {
                compareFile(TURN_A, 0, "before", "afterA", "native-restored-compare.png");
                compareFile(TURN_A, 4, "before", "afterA", "native-restored-compare-utf8.png");
            } else results.add("SKIP restored request A click: its six saved links are absent (restart assertions failed)");
            checkHistoryRows(7, "native-restored-history.png");
            screenshot("native-restored-results.png");
            return;
        }

        sendRequest("Shell request A: edit six SVN source files", TURN_A);
        check("real child process changed all six files preserving their exact MS932/CRLF or UTF-8/LF bytes", diskMatches("afterA", false));
        check("pre-existing local SVN edit remains unchanged", Files.readString(Path.of(string(config, "checkout"))
                .resolve("NativeServer/untouched-local.txt")).equals("pre-existing local change\n"));
        check("command-only execution populates six cumulative Changed files rows", ui(() -> table().getItemCount()) == 6);
        check("six unique project-relative paths and M markers, excluding untouched dirty file", ui(this::correctRows));
        check("request A has six actual registered comparison links", ui(() -> turnLinkCount(TURN_A)) == 6);
        check("empty event index is never labelled no files changed", ui(() ->
                !((Label) field(view, "changedFilesLabel")).getText().contains("no files changed")));
        screenshot("native-shell-results-A.png");
        if (ui(() -> turnLinkCount(TURN_A)) == 6) {
            compareFile(TURN_A, 0, "before", "afterA", "native-shell-compare-A.png");
            compareFile(TURN_A, 4, "before", "afterA", "native-shell-compare-A-utf8.png");
        } else results.add("SKIP request A click: its six comparison links are absent (collection assertion failed)");

        sendRequest("Shell request B: edit the first file again", TURN_B);
        check("second real command changes only the first file from A to B", diskMatches("afterA", true));
        check("cumulative list stays at six while request B has one recorded entry",
                ui(() -> table().getItemCount()) == 6
                        && CodexPlugin.requireDefault().fileChanges().filesForTurn(THREAD, TURN_B).files().size() == 1);
        check("request B has one actual comparison link", ui(() -> turnLinkCount(TURN_B)) == 1);
        if (ui(() -> turnLinkCount(TURN_B)) == 1) {
            compareFile(TURN_B, 0, "afterA", "afterB", "native-shell-compare-B.png");
        } else results.add("SKIP request B click: its comparison link is absent (collection assertion failed)");
        if (ui(() -> turnLinkCount(TURN_A)) == 6) {
            compareFile(TURN_A, 0, "before", "afterA", "native-shell-compare-earlier.png");
            check("request A compare is immutable while disk is request B", diskMatches("afterA", true));
        } else results.add("SKIP earlier request A click: its links remain absent");
        checkHistoryRows(7, "native-shell-history.png");
        CodexPlugin.requireDefault().fileChanges().pendingHistoryWrites().get(20, TimeUnit.SECONDS);
        ui(() -> { page().hideView(view); view = (CodexView) page().showView(VIEW_ID); return null; });
        ui(() -> { invoke(view, "openHistoryThread", new Class<?>[] { String.class }, THREAD); return null; });
        await("recreated View loaded thread", () -> uiValue(() -> text().getText().contains("Shell request B:")));
        awaitHistoryIdle();
        check("View close/recreate retains six rows", ui(() -> table().getItemCount()) == 6);
        screenshot("native-shell-reopened.png");
        String events = Files.readString(state.resolve("emitted-events.jsonl"));
        check("recorded actual transport contains commandExecution but no fileChange or turn diff",
                events.contains("commandExecution") && !events.contains("fileChange") && !events.contains("turn/diff/updated"));
        for (String result : results) System.out.println(result);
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
        return actual.equals(expected) && table().getItemCount() == 6;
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

    private Object blockForTurn(String turn) throws Exception {
        Object renderer = field(view, "chatRenderer");
        for (Object block : ((Map<?, ?>) field(renderer, "fileChangeBlocks")).values())
            if (turn.equals(field(block, "turnId"))) return block;
        return null;
    }

    private int turnLinkCount(String turn) throws Exception {
        Object block = blockForTurn(turn);
        if (block == null) return 0;
        int start = (Integer) field(block, "start"), end = start + (Integer) field(block, "length");
        int count = 0;
        for (Object action : (List<?>) field(field(view, "chatRenderer"), "textActions")) {
            int offset = (Integer) field(action, "start");
            String label = (String) field(action, "label");
            if (offset >= start && offset < end && !label.startsWith("[")) count++;
        }
        return count;
    }

    private int linkOffset(String turn, String label) throws Exception {
        Object block = blockForTurn(turn);
        if (block == null) throw new AssertionError("No recorded change block for " + turn);
        int start = (Integer) field(block, "start"), end = start + (Integer) field(block, "length");
        for (Object action : (List<?>) field(field(view, "chatRenderer"), "textActions")) {
            int offset = (Integer) field(action, "start");
            if (offset >= start && offset < end && label.equals(field(action, "label"))) return offset;
        }
        throw new AssertionError("No comparison action for " + turn + " / " + label);
    }

    private void compareFile(String turn, int fileIndex, String beforeKey, String afterKey, String image) throws Exception {
        var spec = fileSpecs().get(fileIndex);
        clickTurnFile(turn, string(spec, "relative"));
        await("actual Compare opens for " + turn, () -> uiValue(() -> page().getActiveEditor() != null
                && page().getActiveEditor().getEditorInput() instanceof CompareEditorInput input
                && input.getCompareResult() instanceof ICompareInput));
        ICompareInput comparison = ui(() -> (ICompareInput) ((CompareEditorInput) page().getActiveEditor().getEditorInput()).getCompareResult());
        String before = new String(((IStreamContentAccessor) comparison.getRight()).getContents().readAllBytes(), StandardCharsets.UTF_8);
        String after = new String(((IStreamContentAccessor) comparison.getLeft()).getContents().readAllBytes(), StandardCharsets.UTF_8);
        check("actual Compare " + turn + " has exact " + beforeKey + " / " + afterKey + " exact " + string(spec, "encoding") + " text and line endings",
                before.equals(string(spec, beforeKey)) && after.equals(string(spec, afterKey)));
        String leftText = string(spec, beforeKey).split("\r?\n")[1];
        String rightText = string(spec, afterKey).split("\r?\n")[1];
        await("both native Compare panes visible", () -> uiValue(() ->
                visibleText(view.getSite().getShell(), leftText) && visibleText(view.getSite().getShell(), rightText)));
        check("both actual Compare panes are visible for " + turn, true);
        screenshot(image);
        ui(() -> { page().closeAllEditors(false); page().activate(view); return null; });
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
        ui(() -> { dialog.close(); return null; });
    }

    private void clickTurnFile(String turn, String label) throws Exception {
        ui(() -> {
            page().setEditorAreaVisible(true);
            page().activate(view);
            view.getSite().getShell().forceActive();
            view.getSite().getShell().layout(true, true);
            return null;
        });
        Thread.sleep(150); // Native layout only; no mutation is delayed for the collector.
        ui(() -> {
            StyledText widget = text();
            int at = linkOffset(turn, label);
            widget.setFocus(); widget.setSelection(at); widget.showSelection();
            Point location = widget.getLocationAtOffset(at);
            widget.setTopPixel(Math.max(0, widget.getTopPixel() + location.y - widget.getClientArea().height / 2));
            display.update(); return null;
        });
        Thread.sleep(100);
        Point target = ui(() -> {
            StyledText widget = text();
            int at = linkOffset(turn, label);
            Point location = widget.getLocationAtOffset(at);
            Point local = new Point(location.x + 5, location.y + widget.getLineHeight(at) / 2);
            if (!widget.getClientArea().contains(local)) throw new AssertionError("Comparison link outside viewport");
            int hit = widget.getOffsetAtLocation(local);
            if (hit < at || hit >= at + label.length()) throw new AssertionError("Native hit missed comparison link");
            Point screen = widget.toDisplay(local);
            display.setCursorLocation(screen);
            results.add("Native comparison click " + turn + " at=" + screen + " offset=" + hit);
            return screen;
        });
        Thread.sleep(100);
        var delivered = new java.util.concurrent.atomic.AtomicBoolean();
        org.eclipse.swt.widgets.Listener observed = event -> delivered.set(true);
        ui(() -> { text().addListener(SWT.MouseDown, observed); return null; });
        var robot = new java.awt.Robot();
        robot.mouseMove(target.x, target.y);
        robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        Thread.sleep(80);
        robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        await("real OS mouse event delivered", delivered::get);
        ui(() -> { text().removeListener(SWT.MouseDown, observed); return null; });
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
