package jp.updateit.editroom.mcchappy.ui;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/** Real packaged WebKitGTK with the ordinary transcript renderer. */
final class NativeSearchExitAcceptance {
    static void check(Display display) {
        Shell host = new Shell(display);
        try {
            var stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(300, 330);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            stack.topControl = text;
            try (var renderer = new ChatTranscriptRenderer(text, null, null);
                 var control = WebTranscriptControl.install(host, text, renderer)) {
                renderer.setAutoScrollEnabled(false);
                host.open();
                renderer.appendAssistant("先頭の回答");
                renderer.appendAssistant("途中の説明\n".repeat(110));
                renderer.appendAssistant("一致する日本語");
                renderer.appendAssistant("下の説明\n".repeat(45));
                await(display, () -> "web".equals(host.getData("codex.chatRenderer")), "narrow WebView");
                Browser browser = (Browser) stack.topControl;
                host.layout(true, true);
                browser.setBounds(host.getClientArea());
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelectorAll('#log article.assistant').length === 4
                            && innerWidth >= 220 && innerHeight >= 200;
                        """)), "all search exit fixture rows in the visible browser: "
                                + host.getClientArea() + ", browser " + browser.getBounds());
                Object result = browser.evaluate("""
                        const articles = document.querySelectorAll('#log article.assistant');
                        const original = articles[0].querySelector('header button');
                        window.scrollTo(0, 0);
                        original.focus({preventScroll: true});
                        const find = document.getElementById('find');
                        const query = document.getElementById('query');
                        function open(value) {
                          window.codexTranscript.find();
                          query.value = value;
                          query.dispatchEvent(new Event('input', {bubbles: true}));
                          return document.getElementById('count').textContent === '1 / 1';
                        }
                        const count = document.getElementById('count');
                        function diagnose(step, priorY, priorBar) {
                          const focus = document.activeElement;
                          return JSON.stringify({step, count: count.textContent, hidden: find.hidden,
                            focus: focus.tagName, focusedRow: Array.from(articles).indexOf(focus.closest('article')),
                            focusIsOriginal: focus === original, origin:
                            original.getBoundingClientRect().bottom, target: articles[2].getBoundingClientRect().top,
                            y: window.scrollY, priorY, priorBar, height: innerHeight});
                        }
                        if (!open('先頭の回答')) return diagnose('near search');
                        document.getElementById('close').click();
                        if (document.activeElement !== original) return diagnose('near closure');

                        if (!open('一致する日本語') || original.getBoundingClientRect().bottom >= 0)
                          return diagnose('distant search is not visible on a later page');
                        const y = window.scrollY;
                        const bar = find.getBoundingClientRect().height;
                        query.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}));
                        const rect = articles[2].getBoundingClientRect();
                        return find.hidden && document.activeElement === articles[2]
                            && rect.top < innerHeight && rect.bottom > 0
                            && Math.abs(window.scrollY - y) <= bar + 2
                            ? 'ok' : diagnose('distant closure', y, bar);
                        """);
                check("ok".equals(result), "close search must keep the visible result without focusing the old action: " + result);
                System.out.println("PASS native narrow history: close find restores only a visible focus target");
            }
        } finally {
            host.dispose();
        }
    }

    private static void await(Display display, BooleanSupplier ready, String message) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!ready.getAsBoolean()) {
            check(System.nanoTime() < deadline, "timeout: " + message);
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
