package jp.updateit.editroom.mcchappy.ui;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import jp.updateit.editroom.mcchappy.core.MiniJson;

/** Native continuation fixture; the file callback records a target without opening it. */
final class NativePagedFileLinkAcceptance {
    private static final String MODE = "codex.chatRenderer";

    private NativePagedFileLinkAcceptance() { }

    static void verify(Display display) {
        Shell host = new Shell(display);
        var preferences = CodexPlugin.requireDefault().getPreferenceStore();
        boolean before = preferences.getBoolean(PreferenceConstants.CHAT_WEB_VIEW_ENABLED);
        try {
            preferences.setValue(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, true);
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(680, 450);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            var opened = new java.util.ArrayList<String>();
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null,
                         link -> opened.add(link.target()));
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                host.open();
                String target = "./src/main/demo/Widget.java:42";
                String fence = "~~~java\n";
                String body = "x".repeat(10_240 - fence.length() - 9) + " " + target + " after\n";
                renderer.appendAssistant(fence + body + "~~~");
                await(display, () -> "web".equals(host.getData(MODE)), "long code with a file reference");
                Browser browser = (Browser) stack.topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log pre code')?.textContent.startsWith('xxx')
                            && !document.querySelector('#log pre [role=link]');
                        """)), "first code page ends before the reference");
                for (int pass = 0; pass < 2; pass++) {
                    drainAcknowledgment(display);
                    clickPart(browser, "laterPart");
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            const link = document.querySelector('#log pre [role=link]');
                            return link?.textContent === './src/main/demo/Widget.java:42';
                            """)), "file reference opens from its expected continuation");
                    drainAcknowledgment(display);
                    browser.evaluate("""
                            const link = document.querySelector('#log pre [role=link]');
                            link.dispatchEvent(new MouseEvent('click', {ctrlKey:true,detail:1,bubbles:true}));
                            return true;
                            """);
                    int count = pass + 1;
                    await(display, () -> opened.size() == count, "one file callback per click");
                    check(target.equals(opened.get(pass)), "file callback keeps the original path and line");
                    var clipboard = new org.eclipse.swt.dnd.Clipboard(display);
                    try {
                        var plain = org.eclipse.swt.dnd.TextTransfer.getInstance();
                        clipboard.setContents(new Object[]{"not yet copied"}, new org.eclipse.swt.dnd.Transfer[]{plain});
                        browser.evaluate("document.querySelector('#log .bar button').click(); return true;");
                        await(display, () -> body.equals(clipboard.getContents(plain)), "copy full code after navigation");
                    } finally {
                        clipboard.dispose();
                    }
                    clickPart(browser, "earlierPart");
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            return document.querySelector('#log pre code')?.textContent.startsWith('xxx')
                                && !document.querySelector('#log pre [role=link]');
                            """)), "previous code page shows no chopped link");
                }
                System.out.println("PASS native file link and code copy across page continuations");
            }
        } finally {
            preferences.setValue(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, before);
            host.dispose();
        }
    }

    private static void clickPart(Browser browser, String key) {
        String label = MiniJson.stringify(UiMessages.text("view.web." + key));
        check(Boolean.TRUE.equals(browser.evaluate("""
                const step = Array.from(document.querySelectorAll('#log article.assistant .tools button'))
                    .find(button => button.textContent === %s);
                if (!step) return false;
                step.click();
                return true;
                """.formatted(label))), "missing continuation: " + key);
    }

    private static void drainAcknowledgment(Display display) {
        boolean[] done = {false};
        display.asyncExec(() -> done[0] = true);
        await(display, () -> done[0], "prior acknowledgment dispatched");
    }

    private static void await(Display display, BooleanSupplier ready, String description) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (!ready.getAsBoolean()) {
            check(System.nanoTime() < deadline, "timeout: " + description);
            if (!display.readAndDispatch()) {
                display.timerExec(20, () -> { });
                display.sleep();
            }
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
