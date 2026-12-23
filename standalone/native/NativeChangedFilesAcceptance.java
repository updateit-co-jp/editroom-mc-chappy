package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPerspectiveFactory;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchAdvisor;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/** Runs inside the real Eclipse Workbench; no SWT, View or service doubles. */
public final class NativeChangedFilesAcceptance implements IApplication {
    private static final String THREAD = "native-thread";
    private static final String VIEW_ID = "jp.updateit.editroom.mcchappy.ui.views.mcchappy";
    private static final String PROMPT_B = "Native request B: update sample again";
    private final List<String> results = new ArrayList<>();
    private Display display;
    private CodexView view;
    private Path output;
    private Path state;
    private volatile int exitCode;

    @Override public Object start(IApplicationContext context) throws Exception {
        output = Path.of(System.getProperty("codex.native.output"));
        state = Path.of(System.getProperty("codex.native.state"));
        Files.createDirectories(output);
        var preferences = CodexPlugin.requireDefault().getPreferenceStore();
        preferences.setValue(PreferenceConstants.RUNTIME_MODE, PreferenceConstants.RUNTIME_MODE_EXISTING);
        preferences.setValue(PreferenceConstants.EXECUTABLE, System.getProperty("codex.native.executable"));
        // This fixture exercises StyledText clicks independently of WebKit availability.
        preferences.setValue(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, false);
        preferences.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, false);
        preferences.setValue(PreferenceConstants.ECLIPSE_TOOLS_ENABLED, false);
        preferences.setValue(PreferenceConstants.UI_LANGUAGE, PreferenceConstants.UI_LANGUAGE_ENGLISH);
        preferences.setValue(PreferenceConstants.WORKING_PROJECTS, "NativeProject");
        preferences.setValue(PreferenceConstants.DEFAULT_MODEL, "native-fixture");
        preferences.setValue(PreferenceConstants.DEFAULT_EFFORT, "medium");
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject("NativeProject");
        if (!project.exists()) project.create(null);
        if (!project.isOpen()) project.open(null);
        project.refreshLocal(IResource.DEPTH_INFINITE, null);
        display = PlatformUI.createDisplay();
        try {
            PlatformUI.createAndRunWorkbench(display, new WorkbenchAdvisor() {
                // Supply the same resource adapters and input as Eclipse's IDE advisor.
                @Override public void initialize(org.eclipse.ui.application.IWorkbenchConfigurer configurer) {
                    super.initialize(configurer);
                    org.eclipse.ui.ide.IDE.registerAdapters();
                }
                @Override public org.eclipse.core.runtime.IAdaptable getDefaultPageInput() {
                    return ResourcesPlugin.getWorkspace().getRoot();
                }
                @Override public String getInitialWindowPerspectiveId() {
                    return "jp.updateit.editroom.mcchappy.nativechecks.perspective";
                }
                @Override public WorkbenchWindowAdvisor createWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer c) {
                    return new WorkbenchWindowAdvisor(c) {
                        @Override public void preWindowOpen() {
                            c.setInitialSize(new Point(1640, 1000));
                            c.setTitle("Codex native Workbench verification — local fixture");
                            c.setShowStatusLine(true);
                        }
                    };
                }
                @Override public void postStartup() {
                    var intro = PlatformUI.getWorkbench().getIntroManager().getIntro();
                    if (intro != null) PlatformUI.getWorkbench().getIntroManager().closeIntro(intro);
                    Thread runner = new Thread(() -> {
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
                    }, "native-changed-files-acceptance");
                    runner.start();
                }
            });
        } finally { if (!display.isDisposed()) display.dispose(); }
        return exitCode;
    }

    public static final class Perspective implements IPerspectiveFactory {
        @Override public void createInitialLayout(IPageLayout layout) {
            layout.addView(VIEW_ID, IPageLayout.RIGHT, 0.52f, layout.getEditorArea());
            layout.setEditorAreaVisible(true);
        }
    }

    private void runChecks() throws Exception {
        view = ui(() -> {
            var perspective = PlatformUI.getWorkbench().getPerspectiveRegistry()
                    .findPerspectiveWithId("jp.updateit.editroom.mcchappy.nativechecks.perspective");
            if (perspective == null) throw new AssertionError("Missing native test perspective");
            page().setPerspective(perspective);
            return (CodexView) page().showView(VIEW_ID);
        });
        results.add("Native Eclipse UI version=" + org.eclipse.core.runtime.Platform.getBundle("org.eclipse.ui").getVersion());
        results.add("Installed Codex UI=" + CodexPlugin.pluginVersion());
        results.add("Transport=actual CodexUiService + JsonRpcStdioConnection + isolated Python fixture");
        check("Changed files starts hidden and takes no layout space", ui(() -> {
            Composite section = changedFilesSection();
            return !section.getVisible() && ((GridData) section.getLayoutData()).exclude;
        }));
        await("control connection", () -> CodexPlugin.requireDefault().service().isConnected());
        ui(() -> { invoke(view, "openHistoryThread", new Class<?>[] { String.class }, THREAD); return null; });
        await("initial saved conversation", () -> uiValue(() -> text().getText().contains("Native request A")));
        await("full history blocked at fixture gate", () -> Files.exists(state.resolve("history-requested")));
        ui(() -> {
            ((Text) field(view, "prompt")).setText(PROMPT_B);
            ((Button) field(view, "sendButton")).notifyListeners(SWT.Selection, new Event());
            return null;
        });
        await("second request running", () -> uiValue(() -> {
            CodexTurnCoordinator.Run run = (CodexTurnCoordinator.Run) field(view, "selectedRun");
            return run != null && run.busy() && "native-turn-B".equals(run.turnId()) && text().getText().contains(PROMPT_B);
        }));
        Files.writeString(state.resolve("release-history"), "go\n");
        await("full history merged into real View", () -> uiValue(() -> {
            @SuppressWarnings("unchecked") Set<String> pending = (Set<String>) field(view, "changedFilesHistoryLoading");
            return !pending.contains(THREAD) && CodexPlugin.requireDefault().fileChanges()
                    .filesForTurn(THREAD, "native-turn-A").files().size() == 2;
        }));
        String transcript = ui(() -> text().getText());
        String historyPath = "NativeProject / src/sample.txt";
        int fileAt = transcript.indexOf(historyPath), promptAt = transcript.indexOf(PROMPT_B);
        int otherAt = transcript.indexOf("NativeProject / src/more/files/sample.txt");
        check("late backfill expands both duplicate names before request B",
                fileAt >= 0 && fileAt < promptAt && otherAt >= 0 && otherAt < promptAt);
        screenshot("native-backfill.png");

        ui(() -> {
            Table table = table();
            table.setSelection(1);
            invoke(view, "showChangedFiles", new Class<?>[] { String.class }, THREAD);
            check("unchanged cumulative list preserves selected row", table.getSelectionIndex() == 1);
            return null;
        });
        Files.writeString(state.resolve("finish-turn"), "go\n");
        await("second request completes and result is drawn", () -> uiValue(() -> {
            CodexTurnCoordinator.Run run = (CodexTurnCoordinator.Run) field(view, "selectedRun");
            return run != null && !run.busy() && text().getText().contains("Request B changed sample.txt.")
                    && text().getText().lastIndexOf("NativeProject / sample.txt") > text().getText().indexOf(PROMPT_B);
        }));
        check("cumulative table contains two distinct file paths", ui(() -> table().getItemCount()) == 2);
        check("project-relative row label", ui(() -> {
            for (var item : table().getItems()) if ("src/sample.txt".equals(item.getText(1))) return true;
            return false;
        }));
        await("final streamed tail is drawn", () -> uiValue(() -> text().getText().contains("This response is generated by the local test fixture.")));
        check("one continuous response precedes request B Changed files", ui(() -> {
            String value = text().getText();
            String heading = UiMessages.text("view.changes.compactTitle");
            int answer = value.indexOf("Request B changed sample.txt. This response is generated by the local test fixture.");
            int changed = value.indexOf(heading, Math.max(0, answer));
            return answer >= 0 && changed > answer && value.indexOf("M NativeProject / sample.txt", changed) > changed;
        }));
        check("Japanese table cells share their column boundary in StyledText", ui(() -> {
            StyledText widget = text();
            String value = widget.getText();
            int header = value.indexOf("項目\t│ 値");
            int row = value.indexOf("日本語の例\t│ updated");
            return header >= 0 && row >= 0 && !value.contains("| --- | --- |")
                    && widget.getLocationAtOffset(header + "項目\t│ ".length()).x
                            == widget.getLocationAtOffset(row + "日本語の例\t│ ".length()).x;
        }));
        check("arriving changes do not open the hidden panel", ui(() -> !changedFilesSection().getVisible()));
        screenshot("native-results.png");

        String projectPath = Path.of(System.getProperty("codex.native.project")).resolve("src/sample.txt").toString();
        selectPaths("PROJECT_RELATIVE", historyPath);
        selectPaths("ABSOLUTE", projectPath);
        check("absolute paths reach earlier history as well as the current answer", ui(() -> {
            String value = text().getText();
            return value.indexOf(projectPath) >= 0 && value.indexOf(projectPath) < value.indexOf(PROMPT_B)
                    && !value.contains("NativeProject / ");
        }));
        selectPaths("DUPLICATES", "NativeProject / sample.txt");
        check("returning to the default leaves no absolute paths", ui(() -> !text().getText().contains(projectPath)));

        clickTranscript("[" + UiMessages.text("view.changes.diff") + "]", true);
        await("native Compare editor opens from conversation mouse click", () -> uiValue(() ->
                page().getActiveEditor() != null && page().getActiveEditor().getEditorInput() instanceof CompareEditorInput input
                        && input.getCompareResult() instanceof ICompareInput));
        ICompareInput comparison = ui(() -> (ICompareInput) ((CompareEditorInput) page().getActiveEditor().getEditorInput()).getCompareResult());
        String before = new String(((IStreamContentAccessor) comparison.getRight()).getContents().readAllBytes(), StandardCharsets.UTF_8);
        String after = new String(((IStreamContentAccessor) comparison.getLeft()).getContents().readAllBytes(), StandardCharsets.UTF_8);
        check("actual Compare input is request B before/after", before.contains("request A value") && after.contains("request B value"));
        await("both comparison panes are visible in the real Workbench", () -> uiValue(() ->
                visibleText(view.getSite().getShell(), "request A value")
                        && visibleText(view.getSite().getShell(), "request B value")));
        check("both native comparison panes are visible after the link click", true);
        screenshot("native-compare-open.png");
        ui(() -> {
            var editor = page().getActiveEditor();
            page().setEditorAreaVisible(true);
            page().activate(editor);
            page().setPartState(page().getReference(editor), IWorkbenchPage.STATE_MAXIMIZED);
            view.getSite().getShell().layout(true, true);
            return null;
        });
        Thread.sleep(250);
        screenshot("native-compare.png");
        ui(() -> {
            page().setPartState(page().getReference(page().getActiveEditor()), IWorkbenchPage.STATE_RESTORED);
            page().closeAllEditors(false);
            page().setEditorAreaVisible(false);
            return null;
        });

        boolean earlierLink = ui(() -> text().getText().contains(historyPath)
                && text().getText().indexOf(historyPath) < text().getText().indexOf(PROMPT_B));
        if (earlierLink) {
            clickTranscript(historyPath, false);
            await("earlier request Compare editor", () -> uiValue(() -> page().getActiveEditor() != null
                    && page().getActiveEditor().getEditorInput() instanceof CompareEditorInput input
                    && input.getCompareResult() instanceof ICompareInput));
            ICompareInput earlier = ui(() -> (ICompareInput) ((CompareEditorInput) page().getActiveEditor().getEditorInput()).getCompareResult());
            String earlierBefore = new String(((IStreamContentAccessor) earlier.getRight()).getContents().readAllBytes(), StandardCharsets.UTF_8);
            String earlierAfter = new String(((IStreamContentAccessor) earlier.getLeft()).getContents().readAllBytes(), StandardCharsets.UTF_8);
            check("request A comparison remains initial-to-A while the disk contains request B",
                    earlierBefore.contains("initial value") && earlierAfter.contains("request A value")
                            && !earlierAfter.contains("request B value")
                            && Files.readString(Path.of(System.getProperty("codex.native.project")).resolve("src/sample.txt")).contains("request B value"));
            await("earlier comparison panes visible", () -> uiValue(() -> visibleText(view.getSite().getShell(), "initial value")
                    && visibleText(view.getSite().getShell(), "request A value")));
            screenshot("native-compare-earlier.png");
            ui(() -> { page().closeAllEditors(false); page().setEditorAreaVisible(false); return null; });
        } else results.add("SKIP earlier request compare: its conversation link is absent (backfill check already failed)");

        ui(() -> {
            IAction toggle = (IAction) field(view, "showChangedFilesAction");
            toggle.setChecked(true);
            toggle.run();
            check("view menu shows the populated Changed files table", table().isVisible());
            toggle.setChecked(false);
            toggle.run();
            check("view menu hides the whole panel again", !changedFilesSection().isVisible()
                    && ((GridData) changedFilesSection().getLayoutData()).exclude);
            invoke(view, "focusChangedFiles", new Class<?>[0]);
            check("/diff shows the panel and focuses the selected file", toggle.isChecked()
                    && table().isVisible() && table().getSelectionIndex() >= 0 && table().isFocusControl());
            return null;
        });

        // The default must select the exact file, even with JDT installed.
        ui(() -> {
            for (var item : table().getItems()) {
                if ("src/sample.txt".equals(item.getText(1))) table().setSelection(item);
            }
            invoke(view, "revealSelectedChangedFile", new Class<?>[0]);
            return null;
        });
        awaitExplorer(IPageLayout.ID_PROJECT_EXPLORER);
        check("Project Explorer selects src/sample.txt by default", true);

        String packageId = "org.eclipse.jdt.ui.PackageExplorer";
        boolean hasJdt = ui(() -> {
            page().findView(IPageLayout.ID_PROJECT_EXPLORER).getSite().getSelectionProvider()
                    .setSelection(org.eclipse.jface.viewers.StructuredSelection.EMPTY);
            CodexPlugin.requireDefault().getPreferenceStore().setValue(
                    PreferenceConstants.EXPLORER_TARGET, PreferenceConstants.EXPLORER_PACKAGE);
            return PlatformUI.getWorkbench().getViewRegistry().find(packageId) != null;
        });
        clickTranscript("[" + UiMessages.text("view.changes.reveal") + "]", true);
        awaitExplorer(hasJdt ? packageId : IPageLayout.ID_PROJECT_EXPLORER);
        check(hasJdt ? "inline reveal immediately selects src/sample.txt in Package Explorer"
                     : "inline reveal falls back to Project Explorer without JDT", true);

        ThreadChangesDialog dialog = ui(() -> {
            var d = new ThreadChangesDialog(view.getSite().getShell(), CodexPlugin.requireDefault().service(),
                    CodexPlugin.requireDefault().fileChanges(), THREAD, Path.of(System.getProperty("codex.native.project")));
            d.open(); return d;
        });
        await("native virtual history rows", () -> uiValue(() -> ((Table) field(dialog, "table")).getItemCount() == 3
                && !((Boolean) field(dialog, "loading")) && !((Boolean) field(dialog, "loadFailed"))));
        check("native virtual history table contains request A's two rows and request B's row", true);
        screenshot("native-history.png");
        ui(() -> { dialog.close(); return null; });
        CodexPlugin.requireDefault().fileChanges().pendingHistoryWrites().get(10, TimeUnit.SECONDS);

        selectPaths("PROJECT_RELATIVE", historyPath);
        // Close and recreate the actual View, retaining the plugin's collector.
        ui(() -> { page().hideView(view); view = (CodexView) page().showView(VIEW_ID); return null; });
        ui(() -> { invoke(view, "openHistoryThread", new Class<?>[] { String.class }, THREAD); return null; });
        await("recreated View rows", () -> uiValue(() -> table().getItemCount() == 2));
        check("actual View close/recreate retains the cumulative rows", true);
        check("recreated View defaults to hidden", ui(() -> !changedFilesSection().getVisible()));
        await("replayed assistant table", () -> uiValue(() -> text().getText().contains("日本語の例\t│ updated")));
        await("recreated history uses the saved project-relative preference", () -> uiValue(() -> {
            String value = text().getText();
            return value.contains(PROMPT_B) && value.lastIndexOf(historyPath) > value.indexOf(PROMPT_B)
                    && !value.contains("NativeProject / sample.txt");
        }));
        check("reopened conversation honors the saved project-relative preference", true);
        screenshot("native-reopened.png");
        checkLinkedProjectOwnership();
        for (String result : results) System.out.println(result);
    }

    private void selectPaths(String mode, String expected) throws Exception {
        ui(() -> {
            CodexPlugin.requireDefault().getPreferenceStore().setValue(PreferenceConstants.CHANGED_FILE_PATH, mode);
            return null;
        });
        await("existing answer switches to " + mode, () -> uiValue(() -> {
            String value = text().getText();
            return value.contains(PROMPT_B) && value.lastIndexOf(expected) > value.indexOf(PROMPT_B);
        }));
        check("changing the preference updates the existing answer: " + mode, true);
    }

    private void checkLinkedProjectOwnership() throws Exception {
        Path shared = Files.writeString(state.resolve("shared-fixture.txt"), "synthetic linked file");
        ui(() -> {
            var workspace = ResourcesPlugin.getWorkspace().getRoot();
            var first = workspace.getProject("LinkFixtureA");
            first.create(null);
            first.open(null);
            first.getFile("shared-fixture.txt").createLink(shared.toUri(), 0, null);
            check("one linked resource identifies its Eclipse project",
                    "LinkFixtureA".equals(ChangedFileNavigation.labels(shared, state).project()));
            var second = workspace.getProject("LinkFixtureB");
            second.create(null);
            second.open(null);
            second.getFile("shared-fixture.txt").createLink(shared.toUri(), 0, null);
            check("two project links to the same physical file do not guess a project",
                    ChangedFileNavigation.labels(shared, state).project() == null);
            return null;
        });
    }

    private void awaitExplorer(String viewId) throws Exception {
        await("src/sample.txt selected in " + viewId, () -> uiValue(() -> {
            var explorer = page().findView(viewId);
            if (explorer == null || explorer.getSite().getSelectionProvider() == null) return false;
            return explorer.getSite().getSelectionProvider().getSelection() instanceof IStructuredSelection selected
                    && selected.size() == 1 && selected.getFirstElement() instanceof IResource resource
                    && "/NativeProject/src/sample.txt".equals(resource.getFullPath().toPortableString());
        }));
    }

    private void clickTranscript(String label, boolean last) throws Exception {
        ui(() -> {
            page().setEditorAreaVisible(true);
            page().activate(view);
            view.getSite().getShell().forceActive();
            view.getSite().getShell().layout(true, true);
            return null;
        });
        // Let the actual Workbench complete its editor-area layout first.
        Thread.sleep(150);
        ui(() -> {
            StyledText widget = text();
            int at = last ? widget.getText().lastIndexOf(label) : widget.getText().indexOf(label);
            if (at < 0) throw new AssertionError("Missing link: " + label);
            widget.setFocus();
            widget.setSelection(at);
            widget.showSelection();
            Point location = widget.getLocationAtOffset(at);
            widget.setTopPixel(Math.max(0, widget.getTopPixel() + location.y - widget.getClientArea().height / 2));
            display.update();
            return null;
        });
        Thread.sleep(100);
        Point target = ui(() -> {
            StyledText widget = text();
            int at = last ? widget.getText().lastIndexOf(label) : widget.getText().indexOf(label);
            Point location = widget.getLocationAtOffset(at);
            Point local = new Point(location.x + 5, location.y + widget.getLineHeight(at) / 2);
            if (!widget.getClientArea().contains(local)) throw new AssertionError("Link outside visible transcript: " + local);
            int hit = widget.getOffsetAtLocation(local);
            if (hit < at || hit >= at + label.length()) throw new AssertionError("Native link hit test missed: " + hit + " vs " + at);
            Point screen = widget.toDisplay(local);
            results.add("Native click target=" + screen + ", text offset=" + hit + ", label=" + label);
            display.setCursorLocation(screen);
            return screen;
        });
        Thread.sleep(100);
        java.util.concurrent.atomic.AtomicBoolean delivered = new java.util.concurrent.atomic.AtomicBoolean();
        org.eclipse.swt.widgets.Listener observed = event -> {
            delivered.set(true);
            results.add("Native SWT MouseDown delivered at " + event.x + "," + event.y + ", button=" + event.button);
        };
        ui(() -> {
            if (display.getCursorControl() != text()) throw new AssertionError("Native cursor is not over transcript: " + display.getCursorControl());
            text().addListener(SWT.MouseDown, observed);
            return null;
        });
        // Use the operating-system input queue (XTest on this Linux runner).
        // SWT Display.post synthesizes a GDK event and is not a physical-input check.
        java.awt.Robot robot = new java.awt.Robot();
        robot.mouseMove(target.x, target.y);
        robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        Thread.sleep(80);
        robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        await("OS mouse event delivered to native StyledText", delivered::get);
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
    private Composite changedFilesSection() throws Exception { return (Composite) field(view, "changedFilesSection"); }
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
