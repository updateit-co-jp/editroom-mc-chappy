package jp.updateit.editroom.mcchappy.ui;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/** Real SWT and the packaged WebView for horizontal reading-position regressions. */
final class NativeHorizontalViewportAcceptance {
    private static final String MODE = "codex.chatRenderer";
    private static final String PREF = PreferenceConstants.CHAT_WEB_VIEW_ENABLED;
    private static final String FONT = PreferenceConstants.CHAT_WEB_BUNDLED_FONT;

    private NativeHorizontalViewportAcceptance() { }

    static void verify(Display display) {
        Shell host = new Shell(display);
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        boolean bundled = store.getBoolean(FONT);
        boolean enabled = store.getBoolean(PREF);
        try {
            store.setValue(PREF, true);
            store.setValue(FONT, false);
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(670, 440);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                host.open();
                var source = new StringBuilder("|");
                for (int i = 0; i < 18; i++) source.append(" Head-").append(i).append(" |");
                source.append("\n|").append(" --- |".repeat(18))
                      .append("\n|").append(" 日本語 |".repeat(18)).append("\n\n~~~text\n")
                      .append("ordinary code 0123456789 ".repeat(40)).append("\n~~~");
                renderer.setAutoScrollEnabled(false);
                renderer.appendAssistant(source.toString());
                await(display, () -> "web".equals(host.getData(MODE)), "wide code and table rendered");
                Browser browser = (Browser) stack.topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return !!document.querySelector('#log .clip th:nth-child(6)')
                            && !!document.querySelector('#log pre code');
                        """)), "horizontal viewport fixture appears");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const box = document.querySelector('#log .clip');
                        const heading = box.querySelector('th:nth-child(6)').getBoundingClientRect();
                        const pre = document.querySelector('#log pre');
                        box.scrollLeft = heading.left + heading.width * .25 - box.getBoundingClientRect().left;
                        pre.scrollLeft = pre.scrollWidth * .34;
                        window.pinnedLeft = pre.scrollLeft / pre.scrollWidth;
                        window.priorWideBox = box;
                        window.priorWideCode = pre;
                        window.startFontSize = parseFloat(getComputedStyle(pre).fontSize);
                        return box.scrollLeft > 20 && pre.scrollLeft > 20;
                        """)), "both horizontal reading positions are nonzero");
                var bigger = text.getFont().getFontData()[0];
                bigger.setHeight(bigger.getHeight() * 2);
                renderer.applyFont(bigger.toString());
                control.displayChanged();
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return parseFloat(getComputedStyle(document.querySelector('#log pre')).fontSize)
                            >= window.startFontSize * 1.9;
                        """)), "changing the Eclipse conversation font enlarges the WebView code");
                check(horizontalViewportMatches(browser), "font size keeps the same code columns and table heading");
                control.languageChanged(); // Sends a complete projection rather than reusing the DOM.
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return !window.priorWideBox.isConnected && !window.priorWideCode.isConnected;
                        """)), "full replacement of the same message");
                check(horizontalViewportMatches(browser), "same-content rebuild keeps the horizontal reading position");

                store.setValue(FONT, true);
                control.displayChanged();
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return [400, 700].every(weight => Array.from(document.fonts).some(f =>
                            f.family.includes('Codex Transcript Mono') && f.weight === String(weight)
                            && f.status === 'loaded'));
                        """)), "bundled regular and bold fonts loaded after the resize");
                check(horizontalViewportMatches(browser), "late font load keeps the horizontal reading position");
                store.setValue(FONT, false);
                control.displayChanged();
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return !document.documentElement.classList.contains('bundled-mono');
                        """)), "return to Eclipse's font");
                check(horizontalViewportMatches(browser), "switching font family back keeps the reading position");
            }
        } finally {
            store.setValue(FONT, bundled);
            store.setValue(PREF, enabled);
            host.dispose();
        }
        System.out.println("PASS native horizontal code/table positions on font changes and redraw");
    }

    private static boolean horizontalViewportMatches(Browser browser) {
        return Boolean.TRUE.equals(browser.evaluate("""
                const box = document.querySelector('#log .clip');
                const heading = box.querySelector('th:nth-child(6)').getBoundingClientRect();
                const pre = document.querySelector('#log pre');
                const offset = heading.left + heading.width * .25 - box.getBoundingClientRect().left;
                return box.scrollLeft > 20 && pre.scrollLeft > 20 && Math.abs(offset) < 3
                    && Math.abs(pre.scrollLeft / pre.scrollWidth - window.pinnedLeft) < .004;
                """));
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
