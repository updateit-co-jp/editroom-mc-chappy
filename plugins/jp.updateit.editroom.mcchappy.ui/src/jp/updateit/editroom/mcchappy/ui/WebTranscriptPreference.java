package jp.updateit.editroom.mcchappy.ui;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;

/** Staged preference. Neither a probe nor an automatic fallback writes anything. */
final class WebTranscriptPreference {
    private final IPreferenceStore store;
    private final Button legacySwt;
    private final Button bundledFont;
    private final boolean bundledAvailable = WebTranscriptFonts.available();
    // SWT cannot load the WOFF2 assets. Keep the staged WebView choice
    // separate from the effective (unchecked and disabled) SWT control.
    private boolean preferBundled;
    private final Label status;
    private final Composite host;
    private final Runnable validityChanged;
    private TranscriptBrowserSession probe;
    private boolean touched;
    private boolean verified;
    private boolean fontApplied;

    WebTranscriptPreference(Composite parent, IPreferenceStore store, Runnable validityChanged) {
        this.store = store;
        this.validityChanged = validityChanged;
        legacySwt = new Button(parent, SWT.CHECK);
        UiMessages.bindText(legacySwt, "preference.web.enabled");
        legacySwt.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        legacySwt.setSelection(!store.getBoolean(PreferenceConstants.CHAT_WEB_VIEW_ENABLED));
        bundledFont = new Button(parent, SWT.CHECK);
        UiMessages.bindText(bundledFont, "preference.web.bundledFont");
        bundledFont.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        UiMessages.bindToolTip(bundledFont, bundledAvailable
                ? "preference.web.bundledFont.tooltip" : "preference.web.bundledFont.missing");
        preferBundled = store.getBoolean(PreferenceConstants.CHAT_WEB_BUNDLED_FONT);
        updateFontSource();
        bundledFont.addListener(SWT.Selection, event -> {
            preferBundled = bundledFont.getSelection();
            validityChanged.run();
        });
        Label explanation = new Label(parent, SWT.WRAP);
        UiMessages.bindText(explanation, bundledAvailable
                ? "preference.web.hint" : "preference.web.bundledFont.missing");
        GridData explanationData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
        explanationData.widthHint = 560;
        explanation.setLayoutData(explanationData);
        status = new Label(parent, SWT.WRAP);
        GridData hint = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
        hint.widthHint = 560;
        status.setLayoutData(hint);
        host = new Composite(parent, SWT.NONE);
        GridData exclude = new GridData();
        exclude.exclude = true;
        host.setLayoutData(exclude);
        host.setVisible(false);
        legacySwt.addListener(SWT.Selection, event -> changed());
        parent.addListener(SWT.Dispose, event -> close());
        String reason = WebTranscriptControl.sessionBlockReason();
        if (!legacySwt.getSelection() && reason != null) {
            setStatus(UiMessages.text("preference.web.fallback") + "\n" + failureHint(reason));
        }
    }

    private void updateFontSource() {
        boolean canUseBundled = !legacySwt.getSelection() && bundledAvailable;
        bundledFont.setEnabled(canUseBundled);
        bundledFont.setSelection(canUseBundled && preferBundled);
    }

    boolean usesSystemFont() {
        return !bundledFont.getSelection();
    }

    static int fontSize(String encoded, int storedSize) {
        if (storedSize >= 0) return storedSize;
        FontData legacy = ChatTranscriptRenderer.decodeFont(encoded);
        return legacy == null ? 0 : legacy.getHeight();
    }

    static String conversationFont(IPreferenceStore store) {
        String encoded = store.getString(PreferenceConstants.CHAT_FONT);
        int size = store.getInt(PreferenceConstants.CHAT_FONT_SIZE);
        if (size < 0) return encoded;
        FontData data = ChatTranscriptRenderer.decodeFont(encoded);
        if (data == null && size == 0) return "";
        FontData workbench = JFaceResources.getDefaultFont().getFontData()[0];
        if (data == null) data = workbench;
        data.setHeight(size == 0 ? workbench.getHeight() : size);
        return data.toString();
    }

    void defaults() {
        preferBundled = store.getDefaultBoolean(PreferenceConstants.CHAT_WEB_BUNDLED_FONT);
        boolean legacy = !store.getDefaultBoolean(PreferenceConstants.CHAT_WEB_VIEW_ENABLED);
        if (legacy != legacySwt.getSelection()) {
            legacySwt.setSelection(legacy);
            changed();
        } else {
            updateFontSource();
            validityChanged.run();
        }
    }

    private void changed() {
        close();
        verified = false;
        touched = true;
        updateFontSource();
        if (!legacySwt.getSelection()) {
            setStatus(UiMessages.text("preference.web.checking"));
            probe = new TranscriptBrowserSession(host, true, new TranscriptBrowserSession.Client() {
                @Override public void ready() {
                    Map<String, Object> packet = new HashMap<>();
                    packet.put("rows", List.of(Map.of("id", "test", "role", "assistant", "text", "WebView")));
                    probe.render(1, packet);
                }

                @Override public void acknowledged() { finish(null); }
                @Override public void failed(String reason) { finish(reason); }
                @Override public void resync() { finish("ack"); }
                @Override public void event(Map<String, Object> event) { }
            });
            probe.start();
        } else {
            setStatus("");
        }
        validityChanged.run();
    }

    private void finish(String reason) {
        boolean success = reason == null;
        close();
        if (host.isDisposed()) return;
        verified = success;
        if (!success) {
            legacySwt.setSelection(!store.getBoolean(PreferenceConstants.CHAT_WEB_VIEW_ENABLED));
            touched = false;
            updateFontSource();
        }
        setStatus(success ? UiMessages.text("preference.web.ok") : failureHint(reason));
        validityChanged.run();
    }

    private void setStatus(String text) {
        status.setText(text);
        status.requestLayout();
    }

    private static String failureHint(String reason) {
        String platform = SWT.getPlatform();
        String key = switch (reason) {
            case "runtime" -> platform.equals("win32") ? "windows" : "platform";
            case "browser", "engine" -> switch (platform) {
                case "win32" -> "windows";
                case "gtk" -> "linux";
                case "cocoa" -> "macos";
                default -> "";
            };
            default -> "";
        };
        return UiMessages.text(key.isEmpty() ? "preference.web.failed" : "preference.web.failed." + key);
    }

    boolean pending() { return probe != null; }

    void close() {
        if (probe != null) probe.close();
        probe = null;
    }

    boolean save() {
        if (legacySwt.isDisposed() || pending()) return false;
        if (preferBundled != store.getBoolean(PreferenceConstants.CHAT_WEB_BUNDLED_FONT)) {
            store.setValue(PreferenceConstants.CHAT_WEB_BUNDLED_FONT, preferBundled);
            // Apply followed by OK is still display-only unless other settings changed.
            fontApplied = true;
        }
        if (!touched) return fontApplied;
        boolean enabled = !legacySwt.getSelection();
        if (enabled && !verified) return false;
        store.setValue(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, enabled);
        if (enabled) WebTranscriptControl.explicitProbeSucceeded();
        return true;
    }

    // The page saves every field, including unchanged defaults. Observe
    // effective changes, and keep the existing reconnect for everything
    // except the explicitly local display settings.
    static final class ConnectionChanges implements AutoCloseable {
        private final IPreferenceStore store;
        private boolean changed;
        private final IPropertyChangeListener listener = event -> {
            if (!isDisplayPreference(event.getProperty())) changed = true;
        };

        private static boolean isDisplayPreference(String key) {
            return PreferenceConstants.CHAT_FONT.equals(key) || PreferenceConstants.CHAT_FONT_SIZE.equals(key)
                    || PreferenceConstants.UI_FONT_SIZE.equals(key)
                    || PreferenceConstants.UI_LANGUAGE.equals(key)
                    || PreferenceConstants.EXPLORER_TARGET.equals(key)
                    || PreferenceConstants.CHANGED_FILE_PATH.equals(key)
                    || PreferenceConstants.CHAT_WEB_VIEW_ENABLED.equals(key)
                    || PreferenceConstants.CHAT_WEB_BUNDLED_FONT.equals(key);
        }

        ConnectionChanges(IPreferenceStore store) {
            this.store = store;
            store.addPropertyChangeListener(listener);
        }

        boolean changed() { return changed; }
        @Override public void close() { store.removePropertyChangeListener(listener); }
    }
}
