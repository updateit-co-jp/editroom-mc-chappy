package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;

/**
 * Optional view of the same, still live transcript. Keep the native adapter
 * available through bootstrap, on failure, and for the user's "SWT" switch.
 * There is never a second App Server reader, input, or approval path.
 */
final class WebTranscriptControl implements TranscriptBrowserSession.Client, AutoCloseable {
    private static String blockedReason;
    private final StyledText text;
    private final Composite host;
    private final ChatTranscriptRenderer renderer;
    private final StackLayout layout;
    private final TranscriptBrowserSession session;
    private final SwtUiScheduler ui;
    private final WebTranscriptPaging paging;
    private final List<Control> visibilitySources = new ArrayList<>();
    private final Listener onShown = this::resume;
    private Shell observedShell;
    private final Map<String, Runnable> actions = new HashMap<>();
    private Map<String, Runnable> displayedActions = Map.of();
    private String deferredAction;
    private boolean closed, ready, waiting, dirty, scheduled, jump, contentChanged;
    private long epoch = -1;
    private boolean sentJump;
    private Consumer<Control> attachmentDrop;
    private java.util.function.Supplier<java.util.concurrent.CompletableFuture<String>> threadCopy;
    private java.util.function.LongSupplier conversationGeneration;
    private long lastCopyRequest, clipboardGeneration;
    private ThemeKey themeKey;
    private Map<String, Object> theme;
    private java.util.Locale labelLocale;
    private Map<String, String> labels;
    private int selectedItem = -1;
    private long selectedId;

    private WebTranscriptControl(Composite host, StyledText text, ChatTranscriptRenderer renderer) {
        this.host = host;
        this.text = text;
        this.renderer = renderer;
        paging = new WebTranscriptPaging(renderer, this::changed);
        layout = (StackLayout) host.getLayout();
        layout.topControl = text;
        host.setData("codex.chatRenderer", "swt");
        session = new TranscriptBrowserSession(host, false, this);
        ui = new SwtUiScheduler(host.getDisplay(), () -> !closed && !host.isDisposed() && !text.isDisposed());
        host.addListener(SWT.Dispose, event -> close());
        text.addListener(SWT.Modify, event -> {
            if (renderer.isDisplayOnlyUpdate()) displayChanged();
            else changed();
        });
        if (!sessionBlocked() && CodexPlugin.requireDefault().getPreferenceStore()
                .getBoolean(PreferenceConstants.CHAT_WEB_VIEW_ENABLED)) {
            ui.async(() -> { if (!sessionBlocked()) session.start(); }, null);
        }
    }

    static WebTranscriptControl install(Composite host, StyledText text, ChatTranscriptRenderer renderer) {
        return new WebTranscriptControl(host, text, renderer);
    }

    void bind(Consumer<Control> drop) {
        attachmentDrop = drop;
    }

    void bindThreadCopy(java.util.function.LongSupplier generation,
            java.util.function.Supplier<java.util.concurrent.CompletableFuture<String>> source) {
        bindThreadCopy(generation, source, () -> true);
    }

    /** {@code available} hides the control while no saved thread exists, such as right after New thread. */
    void bindThreadCopy(java.util.function.LongSupplier generation,
            java.util.function.Supplier<java.util.concurrent.CompletableFuture<String>> source,
            java.util.function.BooleanSupplier available) {
        conversationGeneration = generation;
        threadCopy = source;
        threadCopyAvailable = available;
    }

    private java.util.function.BooleanSupplier threadCopyAvailable = () -> true;

    static boolean sessionBlocked() { return blockedReason != null; }
    static String sessionBlockReason() { return blockedReason; }
    static void explicitProbeSucceeded() { blockedReason = null; }

    @Override public void ready() {
        ready = true;
        observeVisibility();
        if (attachmentDrop != null) {
            try { attachmentDrop.accept(session.browser()); }
            catch (RuntimeException | SWTError unavailable) {
                // Native WebKit may own the drop target. The always visible
                // SWT prompt and the switch above the view remain drop targets.
            }
        }
        changed();
    }

    void latest() {
        jump = true;
        paging.latest();
        changed();
    }

    void changed() {
        // clear() changes the epoch before firing Modify. The old DOM may
        // still be waiting for an ACK; never show it under the new thread.
        if (!closed && epoch != renderer.displayEpoch() && layout.topControl != text) {
            show(text, "swt");
        }
        contentChanged = true;
        schedule();
    }

    /** Display-only updates: keep the reader where they are, even with auto-scroll on. */
    void displayChanged() { schedule(); }

    private void schedule() {
        if (closed) return;
        if (epoch != renderer.displayEpoch()) {
            // An in-flight packet still needs its ACK, but its Java rows and
            // callbacks no longer belong to the selected conversation.
            paging.invalidate();
            displayedActions = Map.of();
            actions.clear();
            deferredAction = null;
        }
        if (!ready) return;
        dirty = true;
        if (scheduled || waiting || backgroundUpdate()) return;
        scheduled = true;
        ui.async(() -> {
            scheduled = false;
            if (waiting || backgroundUpdate()) return;
            try { send(); }
            catch (RuntimeException | SWTError error) { failed("projection"); }
        }, null);
    }

    private void observeVisibility() {
        for (Control control = host; control != null; control = control.getParent()) {
            visibilitySources.add(control);
            control.addListener(SWT.Show, onShown);
        }
        observedShell = host.getShell();
        observedShell.addListener(SWT.Deiconify, onShown);
    }

    private boolean backgroundUpdate() {
        // Still replace an old conversation promptly; only ordinary updates
        // of the same conversation can be coalesced until it is shown again.
        return epoch == renderer.displayEpoch() && (!host.isVisible() || host.getShell().getMinimized());
    }

    private void resume(Event event) {
        // SWT.Show can precede the visibility flag update; recheck afterwards.
        if (dirty) ui.async(() -> { if (dirty) schedule(); }, null);
    }

    private void send() {
        if (epoch != renderer.displayEpoch()) {
            epoch = renderer.displayEpoch();
            displayedActions = Map.of();
            deferredAction = null;
            paging.reset();
            if (selectedItem >= 0) paging.focusItem(selectedItem, selectedId);
            selectedItem = -1;
        }
        dirty = false;
        waiting = true;
        actions.clear();
        Map<String, Object> packet = new HashMap<>();
        boolean displayOnly = !contentChanged && !jump;
        contentChanged = false;
        packet.put("follow", jump || !displayOnly && paging.atLatest() && renderer.isAutoScrollEnabled());
        packet.put("theme", theme());
        var language = UiMessages.currentLanguage();
        packet.put("lang", language.locale().toLanguageTag());
        packet.put("labels", labels(language));
        if (threadCopy != null && threadCopyAvailable.getAsBoolean()) packet.put("copyThread", UiMessages.text(language, "view.transcript.copyThread"));
        paging.project(packet, actions);
        sentJump = jump;
        jump = false;
        session.render(epoch, packet);
    }

    /** Called after replacing the history page. Hide the old WebView until
     * the new page has actually been painted, including during startup. */
    void historyPage(int selected, long id) {
        // Unlike live chat, a history page opens at its beginning.
        selectedItem = Math.max(0, selected);
        selectedId = id;
        changed();
    }

    long firstVisibleRow() {
        if (closed || !ready || renderer.displayEpoch() != epoch || layout.topControl != session.browser()) {
            return -1;
        }
        // Only ask the bundled shell for a row ID, and only on the explicit
        // history checkbox. Never include text/paths in the executed script.
        try {
            Object result = session.browser().evaluate(
                    "return window.codexTranscript && window.codexTranscript.firstVisibleRow();");
            if (result instanceof String id) return Long.parseLong(id);
        } catch (RuntimeException | SWTError unavailable) {
            // The source view remains available when the optional renderer fails.
        }
        return -1;
    }

    void languageChanged() {
        paging.invalidate();
        changed();
    }

    private Map<String, String> labels(UiLanguage language) {
        var locale = language.locale();
        if (locale.equals(labelLocale)) return labels;
        Map<String, String> translated = new HashMap<>();
        translated.put("copySelection", UiMessages.text(language, "view.transcript.copy"));
        translated.put("selectAll", UiMessages.text(language, "view.transcript.selectAll"));
        translated.put("copied", UiMessages.text(language, "view.transcript.copied"));
        translated.put("copyFailed", UiMessages.text(language, "view.transcript.copyFailed"));
        for (String key : new String[] { "copyCode", "copyTable", "table", "openLink",
                "find", "previous", "next", "close", "notFound" }) {
            translated.put(key, UiMessages.text(language, "view.web." + key));
        }
        labelLocale = locale;
        translated.put("changedFiles", UiMessages.text("view.changes.compactTitle"));
        return labels = Map.copyOf(translated);
    }

    private record ThemeKey(RGB background, Font textFont, boolean bundledFont) { }

    private Map<String, Object> theme() {
        var preferences = CodexPlugin.requireDefault().getPreferenceStore();
        var key = new ThemeKey(text.getBackground().getRGB(), text.getFont(),
                WebTranscriptFonts.available() && preferences.getBoolean(PreferenceConstants.CHAT_WEB_BUNDLED_FONT));
        // Font resources cannot change their data in place. Only query the
        // native font information and format the CSS colors when something changed.
        if (key.equals(themeKey)) return theme;
        var palette = CodexPalette.forBackground(key.background());
        var font = key.textFont().getFontData()[0];
        theme = Map.ofEntries(Map.entry("background", color(palette.transcriptBackground())),
                Map.entry("foreground", color(palette.foreground())), Map.entry("link", color(palette.assistantHeader())),
                Map.entry("codeBackground", color(palette.codeBackground())),
                Map.entry("codeForeground", color(palette.codeForeground())),
                Map.entry("userBackground", color(palette.userBackground())),
                Map.entry("planBackground", color(palette.planBackground())),
                Map.entry("auxiliaryBackground", color(palette.auxiliaryBackground())),
                Map.entry("userHeader", color(palette.userHeader())),
                Map.entry("planHeader", color(palette.planHeader())),
                Map.entry("auxiliaryHeader", color(palette.auxiliaryHeader())),
                Map.entry("selection", color(palette.selectionBackground())), Map.entry("dark", palette.dark()),
                Map.entry("border", color(palette.border())), Map.entry("muted", color(palette.mutedForeground())),
                Map.entry("font", font.getName()), Map.entry("fontPt", font.getHeight()),
                Map.entry("bundledFont", key.bundledFont()),
                // SWT/Cocoa font heights are CSS pixels; elsewhere they are points.
                Map.entry("fontUnit", SWT.getPlatform().equals("cocoa") ? "px" : "pt"),
                Map.entry("codeFont", font.getName()), Map.entry("codePt", font.getHeight()));
        themeKey = key;
        return theme;
    }

    private static String color(RGB rgb) {
        return "#%02x%02x%02x".formatted(rgb.red, rgb.green, rgb.blue);
    }

    @Override public void acknowledged() {
        waiting = false;
        sentJump = false;
        if (renderer.displayEpoch() != epoch) {
            changed();
            return;
        }
        paging.acknowledgeFocus();
        displayedActions = Map.copyOf(actions);
        if (layout.topControl != session.browser()) {
            show(session.browser(), "web");
        }
        if (dirty) schedule();
        else if (deferredAction != null) {
            Runnable action = displayedActions.get(deferredAction);
            deferredAction = null;
            if (action != null) action.run();
        }
    }

    @Override public void resync() {
        waiting = false;
        // A failed paint did not carry out an explicit jump. Retry it only
        // within the same transcript; never move a newly selected thread.
        if (epoch == renderer.displayEpoch()) jump |= sentJump;
        sentJump = false;
        paging.invalidate();
        changed();
    }

    @Override public void shrink() {
        paging.shrink();
        resync();
    }

    @Override public void event(Map<String, Object> event) {
        if (closed || epoch != renderer.displayEpoch()) return;
        switch ((String) event.get("type")) {
            case "action" -> {
                if (!(event.get("id") instanceof String id)) return;
                Runnable action = displayedActions.get(id);
                if (action == null) return;
                // Only an ID retained unchanged by the incoming snapshot may
                // survive a paint. A removed/replaced action is never replayed.
                if (dirty) deferredAction = id;
                else if (!waiting || actions.get(id) == action) action.run();
            }
            case "copyAction" -> copyAction(event);
            case "latest" -> {
                if (!waiting && !dirty && paging.atLatest()) renderer.reachedLatest();
            }
            case "tab" -> session.browser().traverse(Boolean.TRUE.equals(event.get("backward"))
                    ? SWT.TRAVERSE_TAB_PREVIOUS : SWT.TRAVERSE_TAB_NEXT);
            case "copy" -> {
                if (event.get("text") instanceof String value && !value.isEmpty()) {
                    clipboardGeneration++;
                    renderer.copyToClipboard(value);
                }
            }
            default -> { }
        }
    }

    private void copyAction(Map<String, Object> event) {
        if (!(event.get("id") instanceof String id) || !(event.get("request") instanceof Number number)) return;
        long request = number.longValue();
        if (request <= lastCopyRequest || request > 9_007_199_254_740_991L || number.doubleValue() != request) return;
        lastCopyRequest = request;
        long copyGeneration = ++clipboardGeneration;
        if (!"thread".equals(id) || threadCopy == null) {
            // No replay through the generic action queue. The click belongs
            // to the displayed transcript and must resolve while it is valid.
            var action = displayedActions.get(id);
            session.copyResult(request, action instanceof TranscriptDisplay.CopyAction copy && copy.copy());
            return;
        }
        long opened = epoch;
        long generation = conversationGeneration.getAsLong();
        threadCopy.get().whenComplete((value, error) -> ui.async(() -> {
            // Do not overwrite the clipboard after a thread switch or a more
            // recent copy. No body or error detail is sent back into the DOM.
            if (opened == epoch && opened == renderer.displayEpoch() && copyGeneration == clipboardGeneration) {
                session.copyResult(request, generation == conversationGeneration.getAsLong()
                        && error == null && renderer.copyToClipboard(value));
            }
        }, null));
    }

    boolean handles(Control focus) {
        var browser = session.browser();
        return !closed && ready && browser != null && !browser.isDisposed()
                && browser == layout.topControl && (focus == browser || browser.isFocusControl());
    }

    void copy(boolean selectAll) { session.copy(selectAll); }
    void find() { session.find(); }

    private void show(Control control, String kind) {
        if (host.isDisposed()) return;
        boolean focused = layout.topControl != null && !layout.topControl.isDisposed() && layout.topControl.isFocusControl();
        layout.topControl = control;
        host.setData("codex.chatRenderer", kind);
        host.layout(true);
        if (focused) control.setFocus();
    }

    @Override public void failed(String reason) {
        // A single document, script or stalled DOM must never disable the
        // engine for other views. Only an unavailable runtime is IDE-wide.
        boolean runtime = reason.equals("runtime") || reason.equals("engine") || reason.equals("browser");
        if (runtime) blockedReason = reason;
        show(text, "swt");
        close();
        CodexPlugin.logInfo("Transcript using SWT for this " + (runtime ? "session" : "view") + ": " + reason);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        for (Control control : visibilitySources) {
            if (!control.isDisposed()) control.removeListener(SWT.Show, onShown);
        }
        visibilitySources.clear();
        if (observedShell != null && !observedShell.isDisposed()) {
            observedShell.removeListener(SWT.Deiconify, onShown);
        }
        observedShell = null;
        session.close();
        deferredAction = null;
        displayedActions = Map.of();
        actions.clear();
        paging.reset();
    }
}
