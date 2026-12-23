package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.BrowserFunction;
import org.eclipse.swt.browser.LocationAdapter;
import org.eclipse.swt.browser.LocationEvent;
import org.eclipse.swt.browser.ProgressAdapter;
import org.eclipse.swt.browser.ProgressEvent;
import org.eclipse.swt.widgets.Composite;

import jp.updateit.editroom.mcchappy.core.MiniJson;

/** Shared production/probe transport. Only the bundled shell is ever loaded. */
final class TranscriptBrowserSession implements AutoCloseable {
    static final int MAX_BYTES = 64 * 1024;
    private static final int TIMEOUT_MS = 5_000;
    private static final String WEBVIEW2 = "\\Microsoft\\EdgeUpdate\\Clients\\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}";

    // SWT GTK may print a complete execute() script on timeout. Scripts must
    // therefore be constant, even for a Base64-encoded transcript.
    private static final String PULL = "{\"v\":1,\"type\":\"pull\"}";

    private static final String PULL_COPY = "{\"v\":1,\"type\":\"copyResult\"}";
    private String copyResponse;

    private enum Script {
        READY("window.codexTranscript && window.codexTranscript.ready()"),
        RENDER("(() => { const packet = window.codexTranscriptEvent('" + PULL + "');"
                + " if (packet) window.codexTranscript.receive(packet); })()"),
        COPY_RESULT("window.codexTranscript.copyResult(window.codexTranscriptEvent('" + PULL_COPY + "'))"),
        FIND("window.codexTranscript.find()"),
        COPY("window.codexTranscript.copy()"),
        SELECT_ALL("window.codexTranscript.selectAll()");

        final String javascript;
        Script(String source) {
            // GTK converts the last JS expression even for execute().
            javascript = source + ";true;";
        }
    }

    interface Client {
        void ready();
        void acknowledged();
        void resync();
        default void shrink() { resync(); }
        void event(Map<String, Object> event);
        void failed(String reason);
    }

    private final Composite host;
    private final Client client;
    private final SwtUiScheduler scheduler;
    private final boolean probe;
    private final WebTranscriptFonts fonts = new WebTranscriptFonts();
    private Browser browser;
    private BrowserFunction bridge;
    private volatile boolean closed;
    private volatile String pendingPayload;
    private boolean ready, waiting;
    private boolean resyncRetried, limitRetried;
    private long epoch, sequence, deadline;
    private long visibleEpoch = -1, visibleSequence;
    private boolean timerQueued;

    TranscriptBrowserSession(Composite host, boolean probe, Client client) {
        this.host = host;
        this.client = client;
        this.probe = probe;
        scheduler = new SwtUiScheduler(host.getDisplay(), () -> !closed && !host.isDisposed());
    }

    Browser browser() { return browser; }

    void start() {
        String platform = SWT.getPlatform();
        CompletableFuture.supplyAsync(() -> supported(platform)
                        ? TranscriptWebProjection.shell("gtk".equals(platform)) : null)
                .whenComplete((html, error) -> scheduler.async(() -> {
                    if (error != null) fail("assets");
                    else if (html == null) fail("runtime");
                    else open(platform, html);
                }, null));
    }

    private static boolean supported(String platform) {
        String arch = System.getProperty("os.arch", "");
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
        return switch (platform) {
            case "win32" -> x64 && System.getProperty("org.eclipse.swt.browser.EdgeDir") == null
                    && System.getenv("WEBVIEW2_BROWSER_EXECUTABLE_FOLDER") == null
                    && (installed("HKLM\\SOFTWARE\\WOW6432Node") || installed("HKCU\\Software"));
            case "cocoa" -> x64 || arch.equals("aarch64");
            case "gtk" -> x64;
            default -> false;
        };
    }

    // R4_36 presents an IDE-wide IE fallback prompt on missing WebView2.
    // Never construct a default Browser to test it. Check Evergreen first.
    private static boolean installed(String root) {
        String windows = System.getenv("SystemRoot");
        if (windows == null || !Path.of(windows).isAbsolute()) return false;
        Process process = null;
        try {
            process = new ProcessBuilder(Path.of(windows, "System32", "reg.exe").toString(),
                    "query", root + WEBVIEW2, "/v", "pv").redirectErrorStream(true).start();
            if (!process.waitFor(1500, TimeUnit.MILLISECONDS) || process.exitValue() != 0) return false;
            try (var output = process.getInputStream()) {
                String result = new String(output.readNBytes(4096), Charset.defaultCharset());
                return result.lines().anyMatch(TranscriptBrowserSession::runtimeVersion);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | SecurityException e) {
            return false;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    static boolean runtimeVersion(String line) {
        String[] fields = line.strip().split("\\s+");
        return fields.length == 3 && fields[0].equalsIgnoreCase("pv") && fields[1].equals("REG_SZ")
                && fields[2].matches("[1-9][0-9]*(?:\\.[0-9]+){3}");
    }

    private void open(String platform, String html) {
        boolean edge = platform.equals("win32");
        try {
            browser = new Browser(host, edge ? SWT.EDGE : SWT.WEBKIT);
            browser.setVisible(false);
            // An independently disposed browser may have no outstanding ACK
            // or window-close event. Restore SWT after its native teardown.
            browser.addDisposeListener(event -> scheduler.async(() -> fail("disposed"), null));
            if (!(edge ? "edge" : "webkit").equalsIgnoreCase(browser.getBrowserType())) {
                fail("engine");
                return;
            }
            browser.addLocationListener(new LocationAdapter() {
                @Override public void changing(LocationEvent event) {
                    event.doit = !ready && "about:blank".equals(event.location);
                }
            });
            browser.addOpenWindowListener(event -> { event.required = true; event.browser = null; });
            browser.addAuthenticationListener(event -> event.doit = false);
            browser.addCloseWindowListener(event -> scheduler.async(() -> fail("closed"), null));
            browser.addProgressListener(new ProgressAdapter() {
                @Override public void completed(ProgressEvent event) {
                    scheduler.async(() -> {
                        if (!ready) execute(Script.READY);
                    }, null);
                }
            });
            bridge = new BrowserFunction(browser, "codexTranscriptEvent", true, new String[0]) {
                @Override public Object function(Object[] arguments) {
                    if (closed || arguments.length != 1 || !(arguments[0] instanceof String json)) return null;
                    // Exact versioned request; no UI, parsing or model calls in this synchronous path.
                    if (PULL.equals(json)) return pendingPayload;
                    if (PULL_COPY.equals(json)) return copyResponse;
                    if (json.startsWith(WebTranscriptFonts.PREFIX)) return fonts.pull(json);
                    if (json.length() <= MAX_BYTES && json.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES) {
                        // Do not enter a nested SWT event loop inside the browser's COM callback.
                        scheduler.async(() -> receive(json), null);
                    }
                    return null;
                }
            };
            if (!browser.setText(html, false)) { fail("shell"); return; }
            armTimeout();
        } catch (SWTError | RuntimeException | LinkageError e) {
            fail(browser == null ? "browser" : "initialization");
        }
    }

    void render(long generation, Map<String, Object> snapshot) {
        if (closed || !ready || waiting) return;
        if (epoch != generation) resetRecovery();
        epoch = generation;
        snapshot.put("v", 1);
        snapshot.put("epoch", generation);
        snapshot.put("seq", ++sequence);
        byte[] payload = MiniJson.stringify(snapshot).getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_BYTES) { recover(true); return; }
        fonts.enable(!probe && snapshot.get("theme") instanceof Map<?, ?> theme
                && Boolean.TRUE.equals(theme.get("bundledFont")));
        waiting = true;
        pendingPayload = Base64.getEncoder().encodeToString(payload);
        armTimeout();
        execute(Script.RENDER);
    }

    void copy(boolean selectAll) {
        if (!closed && ready) execute(selectAll ? Script.SELECT_ALL : Script.COPY);
    }

    void copyResult(long request, boolean success) {
        if (closed || !ready) return;
        copyResponse = MiniJson.stringify(Map.of("epoch", epoch, "request", request, "success", success));
        try { execute(Script.COPY_RESULT); }
        finally { copyResponse = null; }
    }

    void find() {
        if (!closed && ready) execute(Script.FIND);
    }

    private void execute(Script script) {
        try {
            if (!browser.execute(script.javascript)) fail("script-" + script.name());
        } catch (RuntimeException | SWTError failure) {
            fail("script-" + script.name());
        }
    }

    private void receive(String json) {
        // This callback was enqueued while the browser was still alive.
        if (browser == null || browser.isDisposed()) return;
        Map<String, Object> event;
        try { event = MiniJson.parseObject(json); }
        catch (RuntimeException badEvent) { return; }
        if (!integer(event.get("v"), 1) || !(event.get("type") instanceof String type)) return;
        if (!ready && "ready".equals(type)) {
            ready = true;
            client.ready();
            return;
        }
        if (!ready || !integer(event.get("epoch"), epoch)) return;
        boolean current = integer(event.get("seq"), sequence);
        // During an in-flight update, the user is still interacting with the
        // last acknowledged DOM. Never accept its ack for the new snapshot.
        boolean visible = visibleEpoch == epoch && integer(event.get("seq"), visibleSequence);
        if (waiting && current && type.equals("ack")) {
            pendingPayload = null;
            waiting = false;
            resetRecovery();
            visibleEpoch = epoch;
            visibleSequence = sequence;
            client.acknowledged();
        } else if (waiting && current && type.equals("error")) {
            recover("limit".equals(event.get("reason")));
        } else if (!probe && (visible || current)
                && (type.equals("tab") || type.equals("copy") || type.equals("copyAction")
                        || type.equals("action") || type.equals("latest"))) {
            client.event(event);
        }
    }

    private static boolean integer(Object actual, long expected) {
        return actual instanceof Number number && number.longValue() == expected && number.doubleValue() == expected;
    }

    private void armTimeout() {
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        if (timerQueued) return;
        timerQueued = true;
        scheduler.timer(TIMEOUT_MS, this::checkTimeout, null);
    }

    private void checkTimeout() {
        timerQueued = false;
        if (closed || host.isDisposed() || ready && !waiting) return;
        long remaining = deadline - System.nanoTime();
        if (remaining > 0) {
            timerQueued = true;
            scheduler.timer((int) Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining)), this::checkTimeout, null);
            return;
        }
        if (!probe && (!host.isVisible() || host.getShell().getMinimized()
                || System.nanoTime() - deadline > TimeUnit.SECONDS.toNanos(2))) {
            armTimeout();
        } else if (!ready || probe) {
            fail("startup-timeout");
        } else {
            recover(false);
        }
    }

    private void recover(boolean limit) {
        if (probe || (limit ? limitRetried : resyncRetried)) {
            fail(limit ? "content-limit" : "ack");
            return;
        }
        pendingPayload = null;
        waiting = false;
        // A timeout does not tell us whether the unacknowledged frame fit.
        // Try one recovery of each kind, but never retry either kind twice.
        if (limit) {
            limitRetried = true;
            client.shrink();
        } else {
            resyncRetried = true;
            client.resync();
        }
    }

    private void resetRecovery() {
        resyncRetried = limitRetried = false;
    }

    private void fail(String reason) {
        if (closed) return;
        close();
        client.failed(reason);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        fonts.enable(false);
        pendingPayload = null;
        if (bridge != null && !bridge.isDisposed()) bridge.dispose();
        if (browser != null && !browser.isDisposed()) browser.dispose();
    }
}
