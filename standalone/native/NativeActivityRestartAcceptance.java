package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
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
import org.eclipse.ui.application.WorkbenchAdvisor;

/** A live turn and a cold restore, or a separate single-session continuity probe. */
public final class NativeActivityRestartAcceptance implements IApplication {
    private static final String VIEW = "jp.updateit.editroom.mcchappy.ui.views.mcchappy";
    private static final String PERSPECTIVE = "jp.updateit.editroom.mcchappy.restart.perspective";
    private static final String QUESTION = "Activity restart probe";
    private static final String ANSWER = "Synthetic answer";
    private final Path state = Path.of(System.getProperty("probe.state"));
    private final boolean restore = "restore".equals(System.getProperty("probe.phase"));
    private final boolean continuity = "continuity".equals(System.getProperty("probe.phase"));
    private final boolean web = "web".equals(System.getProperty("probe.expect"));
    private Display display;
    private CodexView view;
    private int exit = 1;

    public static final class Perspective implements IPerspectiveFactory {
        @Override public void createInitialLayout(IPageLayout layout) {
            layout.addView(VIEW, IPageLayout.RIGHT, 0.4f, layout.getEditorArea());
            layout.setEditorAreaVisible(true);
        }
    }

    @Override public Object start(IApplicationContext context) throws Exception {
        var prefs = CodexPlugin.requireDefault().getPreferenceStore();
        prefs.setValue(PreferenceConstants.RUNTIME_MODE, PreferenceConstants.RUNTIME_MODE_EXISTING);
        prefs.setValue(PreferenceConstants.EXECUTABLE, System.getProperty("probe.cli"));
        prefs.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, false);
        prefs.setValue(PreferenceConstants.ECLIPSE_TOOLS_ENABLED, false);
        prefs.setValue(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, web);
        prefs.setValue(PreferenceConstants.CHAT_CONVERSATION_ONLY, false);
        prefs.setValue(PreferenceConstants.UI_LANGUAGE, PreferenceConstants.UI_LANGUAGE_ENGLISH);
        prefs.setValue(PreferenceConstants.WORKING_PROJECTS, continuity ? "" : "RestartProject");
        if (continuity) prefs.setValue(PreferenceConstants.FAST_MODE_ENABLED, true);
        prefs.setValue(PreferenceConstants.DEFAULT_MODEL, "gpt-5.4");
        prefs.setValue(PreferenceConstants.DEFAULT_EFFORT, continuity ? "low" : "medium");
        var project = ResourcesPlugin.getWorkspace().getRoot().getProject("RestartProject");
        if (!project.exists()) project.create(null);
        if (!project.isOpen()) project.open(null);

        display = PlatformUI.createDisplay();
        try {
            PlatformUI.createAndRunWorkbench(display, new WorkbenchAdvisor() {
                @Override public String getInitialWindowPerspectiveId() { return PERSPECTIVE; }
                @Override public void postStartup() {
                    var intro = PlatformUI.getWorkbench().getIntroManager();
                    if (intro.getIntro() != null) intro.closeIntro(intro.getIntro());
                    display.asyncExec(() -> {
                        try {
                            view = (CodexView) PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                                    .getActivePage().showView(VIEW);
                            exercise();
                            System.out.println("PASS activity " + System.getProperty("probe.phase"));
                            exit = 0;
                        } catch (Throwable error) {
                            error.printStackTrace();
                            if (view != null) System.err.println("Transcript: " + transcript().getText());
                        } finally {
                            PlatformUI.getWorkbench().close();
                        }
                    });
                }
            });
        } finally {
            if (!display.isDisposed()) display.dispose();
        }
        return exit;
    }

    private void exercise() throws Exception {
        var page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
        page.activate(view);
        var shell = view.getSite().getShell();
        shell.setSize(1500, 1050);
        shell.forceActive();
        page.setPartState(page.getReference(view), IWorkbenchPage.STATE_MAXIMIZED);
        shell.layout(true, true);

        await("connection", () -> CodexPlugin.requireDefault().service().isConnected());
        if (continuity) {
            verifyContinuity();
            return;
        }
        Path id = state.resolve("thread-id");
        if (restore) {
            Button history = (Button) field(view, "historyToggleButton");
            history.setSelection(true);
            history.notifyListeners(SWT.Selection, new Event());
            Table threads = (Table) field(view, "historyTable");
            await("the only saved thread", () -> threads.isVisible() && threads.getItemCount() == 1);
            check(threads.getItem(0).getData() instanceof jp.updateit.editroom.mcchappy.core.ThreadHistoryPage.Entry entry
                    && Files.readString(id).equals(entry.id()), "history entry belongs to the original thread");
            threads.setSelection(0);
            Event open = new Event();
            open.item = threads.getItem(0);
            threads.notifyListeners(SWT.DefaultSelection, open);
        } else {
            // A local model provider need not return a catalog. Select a concrete model before sending.
            var select = CodexView.class.getDeclaredMethod("applyThreadSettings", String.class, String.class);
            select.setAccessible(true);
            select.invoke(view, "gpt-5.4", "medium");
            ((Text) field(view, "prompt")).setText(QUESTION);
            ((Button) field(view, "sendButton")).notifyListeners(SWT.Selection, new Event());
        }
        await("complete turn", () -> {
            check(!transcript().getText().contains("Send failed"), "turn failed");
            return transcript().getText().contains(ANSWER) && !(boolean) field(view, "turnPresentationActive");
        });
        if (!restore) Files.writeString(id, (String) field(view, "threadId"));
        check(Files.readString(id).equals(field(view, "threadId")), "same CLI thread");
        String text = transcript().getText();
        check(!text.contains("<codex-eclipse-desktop-automation>"), "internal desktop instructions are not part of the question");
        for (String token : List.of(QUESTION, ANSWER)) {
            check(text.indexOf(token) >= 0 && text.indexOf(token) == text.lastIndexOf(token), "one " + token);
        }

        var renderer = (ChatTranscriptRenderer) field(view, "chatRenderer");
        var blocks = (List<?>) field(renderer, "activityBlocks");
        check(blocks.size() == 1, "one activity card");
        var block = blocks.getFirst();
        var snapshot = (TurnActivityTracker.Snapshot) field(block, "snapshot");
        var detail = ChatTranscriptRenderer.class.getDeclaredMethod("activityDetail", block.getClass(), String.class);
        detail.setAccessible(true);
        var signature = new StringBuilder();
        for (var row : snapshot.sections()) {
            signature.append(row.label()).append(" | ").append(row.summary()).append(" | ")
                    .append(row.event()).append(" | ").append(row.hasDetails()).append('\n');
            if (row.hasDetails()) signature.append(detail.invoke(renderer, block, row.id())).append('\n');
        }
        System.out.println("Activity rows: " + snapshot.sections().size() + "; operations: " + snapshot.operationCount());
        check(snapshot.operationCount() == 4, "count shell commands and search, not elapsed time or notices");
        check(transcript().getText().contains(UiMessages.text("view.thinking.steps", 4)),
                "visible count must match the four actual operations");
        var summaries = snapshot.sections().stream().map(TurnActivityTracker.SectionSummary::summary).toList();
        check(summaries.stream().filter(s -> s.contains("REPEATED")).count() == 2, "same command twice");
        var commands = summaries.stream().filter(s -> s.startsWith("$ ")).toList();
        check(commands.size() == 3 && commands.stream().anyMatch(s -> s.contains("FIRST")), "all commands");
        check(summaries.stream().anyMatch(s -> s.contains("webSearch")), "search recorded");
        if (web) {
            await("WebKit card", () -> browser() != null && Boolean.TRUE.equals(browser().evaluate(
                    "return document.querySelectorAll('#log article.activity button').length === 1;")));
            click("true");
        } else {
            activate(UiMessages.text("view.thinking.showDetails"));
        }
        await("expanded operations", () -> body().contains("FIRST") && body().contains("REPEATED"));
        check((body().indexOf("FIRST") < body().indexOf("REPEATED")) == commands.getFirst().contains("FIRST"),
                "visible command order");
        check(!body().contains("FIRST-RESULT"), "initially collapsed command body");
        if (web) click("b.textContent.includes('FIRST')");
        else activate("FIRST");
        await("expanded command output", () -> body().contains("FIRST-RESULT"));
        signature.append(body());
        Path expected = state.resolve("live-card");
        Path duration = state.resolve("live-duration");
        String elapsed = field(block, "elapsedMillis").toString();
        if (restore) {
            if (!Files.readString(expected).equals(signature.toString())) {
                throw new AssertionError("Activity changed. Before:\n" + Files.readString(expected) + "\nAfter:\n" + signature);
            }
            System.out.println("PASS same ordered rows, details, and expanded card");
            String original = Files.readString(duration);
            check(original.equals(elapsed), "elapsed time: " + original + " -> " + elapsed);
        } else {
            Files.writeString(expected, signature);
            Files.writeString(duration, elapsed);
        }
    }

    private void verifyContinuity() throws Exception {
        var select = CodexView.class.getDeclaredMethod("applyThreadSettings", String.class, String.class);
        select.setAccessible(true);
        select.invoke(view, "gpt-5.4", "low");
        check(((Button) field(view, "fastModeButton")).getSelection(), "Fast mode");
        send("RestartProject の編集可能なテキストを確認して。識別子 FIRST-n8m5", "BLOCKED-h3z7");
        var id = (String) field(view, "threadId");
        send("じゃあ4ファイル編集して、ダミー10件作成、2件削除。SECOND-k0p8", "Continued successfully");
        check(id.equals(field(view, "threadId")), "normal follow-up must resume the original thread");

        // Confirm All open projects without changing it. This must not invalidate the CLI thread.
        acceptNextDialog();
        toolbar("view.workingProjects.select").notifyListeners(SWT.Selection, new Event());
        send("THIRD-d7q1", "Reselected successfully");
        check(id.equals(field(view, "threadId")), "reselecting the same scope must resume the original thread");

        // Opening another project changes the scope even without clicking the selector.
        var extra = ResourcesPlugin.getWorkspace().getRoot().getProject("AnotherProject");
        extra.create(null);
        extra.open(null);
        ((Text) field(view, "prompt")).setText("FOURTH-w8c4");
        expectScopeWarning(id);
        extra.close(null);
        submit("Restored successfully");
        check(id.equals(field(view, "threadId")), "reverting the scope must allow the original thread");
        extra.open(null);
        ((Text) field(view, "prompt")).setText("FIFTH-f4r3");
        expectScopeWarning(id);
        toolbar("view.newThread").notifyListeners(SWT.Selection, new Event());
        submit("New context");
        check(!id.equals(field(view, "threadId")), "explicit new thread must not reuse the previous one");
    }

    private Button toolbar(String key) {
        var label = (Label) field(view, "projectScopeLabel");
        return java.util.Arrays.stream(label.getParent().getChildren())
                .filter(c -> c instanceof Button b && UiMessages.text(key).equals(b.getText()))
                .map(Button.class::cast).findFirst().orElseThrow();
    }

    private void acceptNextDialog() {
        display.asyncExec(() -> {
            var dialog = display.getActiveShell();
            check(dialog != null && dialog != view.getSite().getShell(), "expected modal dialog");
            dialog.getDefaultButton().notifyListeners(SWT.Selection, new Event());
        });
    }

    private void expectScopeWarning(String id) {
        String draft = ((Text) field(view, "prompt")).getText();
        Object previous = field(view, "selectedRun");
        acceptNextDialog();
        ((Button) field(view, "sendButton")).notifyListeners(SWT.Selection, new Event());
        check(previous == field(view, "selectedRun") && id.equals(field(view, "threadId"))
                && draft.equals(((Text) field(view, "prompt")).getText()), "scope mismatch preserves run and draft");
    }

    private void send(String question, String reply) throws Exception {
        ((Text) field(view, "prompt")).setText(question);
        submit(reply);
    }

    private void submit(String reply) throws Exception {
        ((Button) field(view, "sendButton")).notifyListeners(SWT.Selection, new Event());
        await("follow-up " + reply, () -> {
            check(!transcript().getText().contains("Send failed"), "turn failed");
            check(!transcript().getText().contains("Context mismatch"), "model received incorrect context");
            var run = (CodexTurnCoordinator.Run) field(view, "selectedRun");
            return transcript().getText().contains(reply) && run != null && !run.busy()
                    && !(boolean) field(view, "turnPresentationActive");
        });
    }

    private void activate(String label) {
        view.getSite().getShell().layout(true, true);
        int offset = transcript().getText().indexOf(label);
        check(offset >= 0, "missing disclosure: " + label);
        transcript().setSelection(offset);
        transcript().showSelection();
        Point first = transcript().getLocationAtOffset(offset);
        transcript().setTopPixel(Math.max(0, transcript().getTopPixel() + first.y - transcript().getClientArea().height / 2));
        if (first.x >= transcript().getClientArea().width) {
            transcript().setHorizontalPixel(transcript().getHorizontalPixel() + first.x - transcript().getClientArea().width / 2);
        }
        display.update();
        Point start = transcript().getLocationAtOffset(offset);
        Event click = new Event();
        click.button = 1;
        click.x = start.x + 2;
        click.y = start.y + transcript().getLineHeight(offset) / 2;
        check(transcript().getClientArea().contains(click.x, click.y), "visible disclosure: " + label
                + " at " + start + " in " + transcript().getClientArea());
        transcript().notifyListeners(SWT.MouseDown, click);
    }

    private Browser browser() {
        var host = transcript().getParent();
        return ((StackLayout) host.getLayout()).topControl instanceof Browser b ? b : null;
    }

    private String body() {
        if (!web) {
            var renderer = (ChatTranscriptRenderer) field(view, "chatRenderer");
            var block = ((List<?>) field(renderer, "activityBlocks")).getFirst();
            int start = (int) field(block, "start"), header = (int) field(block, "headerLength");
            return transcript().getTextRange(start + header, (int) field(block, "length") - header);
        }
        return (String) browser().evaluate("return document.querySelector('#log article.activity .prose')?.textContent || '';");
    }

    private void click(String predicate) throws Exception {
        // GTK can expose the new DOM before the SWT render acknowledgment.
        // Acknowledging one paint can also schedule another, replacing action IDs.
        Object webTranscript = field(view, "webTranscript");
        boolean[] drained = {false};
        display.asyncExec(() -> drained[0] = true);
        await("acknowledged WebKit activity before click", () -> drained[0]
                && !(boolean) field(webTranscript, "waiting") && !(boolean) field(webTranscript, "dirty"));
        check(Boolean.TRUE.equals(browser().evaluate("""
                const bts = document.querySelectorAll('#log article.activity button');
                const button = Array.from(bts).find(b => %s);
                if (!button || !button.getClientRects().length) return false;
                button.click();
                return true;
                """.formatted(predicate))), "click " + predicate);
    }

    private StyledText transcript() { return (StyledText) field(view, "transcript"); }

    private static Object field(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private void await(String label, Callable<Boolean> ready) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!ready.call()) {
            check(System.nanoTime() < deadline, "timeout: " + label);
            if (!display.readAndDispatch()) Thread.sleep(10);
        }
    }

    private static void check(boolean ok, String description) {
        if (!ok) throw new AssertionError(description);
    }

    @Override public void stop() {
        if (display != null && !display.isDisposed()) display.asyncExec(() -> PlatformUI.getWorkbench().close());
    }
}
