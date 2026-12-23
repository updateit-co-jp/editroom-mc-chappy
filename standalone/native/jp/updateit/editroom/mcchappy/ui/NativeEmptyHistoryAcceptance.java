package jp.updateit.editroom.mcchappy.ui;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;

import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive;

/** Real history controls with no remote connection and only synthetic attachment metadata. */
final class NativeEmptyHistoryAcceptance {
    static void check(Display display, String expected) throws Exception {
        var preferences = CodexPlugin.requireDefault().getPreferenceStore();
        String key = PreferenceConstants.CHAT_WEB_VIEW_ENABLED;
        boolean wasEnabled = preferences.getBoolean(key);
        // The shared suite still needs to test OFF before the first failed browser startup.
        // Exercise the same SWT history controls without probing here on machines without WebKit.
        if ("fallback".equals(expected)) preferences.setValue(key, false);
        Shell parent = new Shell(display);
        var dialog = new ThreadHistoryDialog(parent, null, new FileChangeSupport(), "empty-history", null);
        try (var archive = new ThreadHistoryArchive()) {
            parent.open();
            dialog.open();
            Button reload = field(dialog, "reload", Button.class);
            await(display, reload::getEnabled, "initial offline load");
            var body = field(dialog, "body", HistoryConversation.class);
            var raw = field(body, "source", StyledText.class);
            var original = field(body, "original", Button.class);
            var jump = field(dialog, "itemJump", Combo.class);
            var fold = field(dialog, "fold", Button.class);
            var previous = field(dialog, "previous", Button.class);
            var next = field(dialog, "next", Button.class);
            var page = field(dialog, "pageLabel", Label.class);
            var turns = field(dialog, "turns", Table.class);
            var hits = field(dialog, "hitTable", Table.class);
            var search = field(dialog, "search", Text.class);
            var searchStatus = field(dialog, "searchStatus", Label.class);
            check(!original.getEnabled() && !original.setFocus(), "no source toggle on an unloaded view");
            check(!jump.getEnabled() && !jump.setFocus() && !fold.getEnabled() && !fold.setFocus(),
                    "no item or fold focus targets without items");

            set(dialog, "archive", archive);
            set(dialog, "complete", true);
            refresh(dialog);
            check(UiMessages.text("history.empty").equals(raw.getText()) && !raw.getText().isBlank()
                    && raw.getText().indexOf("history.empty") < 0, "a completed empty history explains its state");
            check(turns.getItemCount() == 0 && !previous.getEnabled() && !next.getEnabled()
                    && page.getText().isEmpty(), "empty history has no page navigation");
            search.setText("never-present");
            search.notifyListeners(SWT.DefaultSelection, new Event());
            await(display, () -> UiMessages.text("history.search.none").equals(searchStatus.getText()),
                    "search in completed empty archive yields no matches");
            check(hits.getItemCount() == 0, "no synthetic search results");

            var attachment = Map.of("type", "userMessage", "content",
                    List.of(Map.of("type", "localImage", "path", "images/attached-猫.png")));
            archive.append(new ThreadDetailsPage(List.of(Map.of("id", "header-only", "items", List.of()),
                    Map.of("id", "attached", "items", List.of(attachment))), null));
            archive.append(new ThreadDetailsPage(List.of(Map.of("id", "attached", "items",
                    List.of(Map.of("type", "agentMessage", "text", "続きの回答")))), null, true));
            refresh(dialog);
            await(display, () -> raw.getText().contains("attached-猫.png"), "attachment-only first page");
            check(original.getEnabled() && !original.getSelection() && jump.getEnabled()
                    && fold.getEnabled() && !previous.getEnabled() && next.getEnabled(),
                    "attachment metadata permits source and page navigation but does not select source by default");
            var transcript = field(body, "transcript", StyledText.class);
            check(transcript.getText().contains("attached-猫.png")
                    && !transcript.getText().contains(UiMessages.text("view.message.copy")),
                    "attachment-only entry is literal, with no empty message-copy action");
            if ("web".equals(expected)) {
                Composite host = field(body, "host", Composite.class);
                await(display, () -> "web".equals(host.getData("codex.chatRenderer")), "attachment WebView");
                Browser browser = (Browser) ((StackLayout) host.getLayout()).topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const log = document.getElementById('log');
                        return log.textContent.includes('attached-猫.png')
                            && !log.querySelector('article header button');
                        """)), "attachment metadata without an empty WebView copy button");
            }

            search.setText("attached-猫.png");
            search.notifyListeners(SWT.DefaultSelection, new Event());
            await(display, () -> hits.getItemCount() == 1, "locate attachment metadata");
            hits.setSelection(0);
            hits.notifyListeners(SWT.Selection, new Event());
            await(display, () -> original.getSelection() && search.getText().equals(raw.getSelectionText()),
                    "attachment search keeps an exact source selection");
            var clipboard = new Clipboard(display);
            try {
                raw.copy();
                check("attached-猫.png".equals(clipboard.getContents(TextTransfer.getInstance())),
                        "copy the selected attachment metadata, not the whole page");
            } finally {
                clipboard.dispose();
            }

            next.notifyListeners(SWT.Selection, new Event());
            await(display, () -> raw.getText().contains("続きの回答") && previous.getEnabled()
                    && !next.getEnabled(), "next history page after attachment");
            previous.notifyListeners(SWT.Selection, new Event());
            await(display, () -> raw.getText().contains("attached-猫.png") && !previous.getEnabled()
                    && next.getEnabled(), "return to attachment page");
            turns.setSelection(1);
            turns.notifyListeners(SWT.Selection, new Event());
            await(display, () -> raw.getText().contains("header-only"), "request with no items");
            check(!original.getEnabled() && !fold.getEnabled() && !jump.getEnabled()
                    && !previous.getEnabled() && !next.getEnabled(),
                    "header-only request does not expose inert item, source or page actions");
            System.out.println("PASS native empty and attachment-only history: focus, exact copy, search and paging");
        } finally {
            dialog.close();
            parent.dispose();
            preferences.setValue(key, wasEnabled);
        }
    }

    private static <T> T field(Object owner, String name, Class<T> type) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(owner));
    }

    private static void set(Object owner, String name, Object value) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }

    private static void refresh(ThreadHistoryDialog dialog) throws Exception {
        var method = ThreadHistoryDialog.class.getDeclaredMethod("refreshAll");
        method.setAccessible(true);
        method.invoke(dialog);
    }

    private static void await(Display display, BooleanSupplier ready, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            while (display.readAndDispatch()) { }
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        check(false, message);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
