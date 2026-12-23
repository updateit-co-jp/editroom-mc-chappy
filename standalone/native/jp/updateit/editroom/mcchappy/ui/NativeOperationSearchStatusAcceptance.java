package jp.updateit.editroom.mcchappy.ui;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.widgets.Display;

/** Probe the live-region DOM while real restored operations are rendered. */
final class NativeOperationSearchStatusAcceptance {
    private NativeOperationSearchStatusAcceptance() { }

    static void verify(Display display, ChatTranscriptRenderer renderer, Browser browser) {
        check(Boolean.TRUE.equals(browser.evaluate("""
                window.codexTranscript.find();
                const query = document.getElementById('query');
                const status = document.getElementById('count');
                query.value = '$ example';
                query.dispatchEvent(new Event('input', {bubbles:true}));
                window.countWrites = 0;
                window.countObserver = new MutationObserver(records => { window.countWrites += records.length; });
                window.countObserver.observe(status, {childList:true, subtree:true, characterData:true});
                return document.activeElement === query && status.textContent === '1 / 1'
                    && status.getAttribute('role') === 'status' && status.getAttribute('aria-live') === 'polite';
                """)), "Find on expanded operation exposes a polite status");
        renderer.appendAssistant("Unrelated update while reading operation details");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.getElementById('log').textContent.includes('Unrelated update while reading operation details');
                """)), "passive WebView update with the same match count");
        check(Boolean.TRUE.equals(browser.evaluate("""
                return document.getElementById('count').textContent === '1 / 1'
                    && document.activeElement === document.getElementById('query')
                    && window.countWrites + window.countObserver.takeRecords().length === 0;
                """)), "same count is not written again on a passive update");
        check(Boolean.TRUE.equals(browser.evaluate("""
                document.getElementById('query').dispatchEvent(new Event('input', {bubbles:true}));
                const status = document.getElementById('count');
                const changed = window.countObserver.takeRecords().length;
                window.countWrites = 0;
                return status.textContent === '1 / 1' && changed > 0;
                """)), "an explicit search can repeat the same count");
        renderer.appendAssistant("Another actual match: $ example");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.getElementById('count').textContent === '1 / 2'
                    && window.countWrites + window.countObserver.takeRecords().length > 0;
                """)), "a meaningful change still updates the polite status");
        browser.evaluate("""
                window.countObserver.disconnect();
                document.getElementById('close').click();
                return true;
                """);
        System.out.println("PASS native operation search status updates only for real changes or explicit searches");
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
