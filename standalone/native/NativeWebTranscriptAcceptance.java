package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.equinox.app.IApplication;
import org.eclipse.equinox.app.IApplicationContext;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Spinner;

import jp.updateit.editroom.mcchappy.core.MiniJson;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;

/** Real SWT, packaged resources, and the production renderer. No Codex connection. */
public final class NativeWebTranscriptAcceptance implements IApplication {
    private static final String MODE = "codex.chatRenderer";
    private static final String PREF = PreferenceConstants.CHAT_WEB_VIEW_ENABLED;
    private static final String FONT = PreferenceConstants.CHAT_WEB_BUNDLED_FONT;
    private static final String FINAL = """
            例: `東京`

            | 名前 | 件数 |
            | --- | ---: |
            | 東京 | 2 |
            """ + "| 大阪 | 1 |\n".repeat(25) + """

            ~~~java
            int count = 2;
            ~~~
            """;

    private static void checkActivityCollapsePosition(Display display) {
        Shell shell = new Shell(display);
        try {
            StackLayout stack = new StackLayout();
            shell.setLayout(stack);
            shell.setSize(520, 380);
            StyledText text = new StyledText(shell, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            stack.topControl = text;
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(shell, text, renderer)) {
                shell.open();
                renderer.setAutoScrollEnabled(false);
                renderer.appendUser("操作ログを確認する");
                var command = new jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message(Role.COMMAND,
                        "$ echo logs\n" + "通常の処理ログの1行\n".repeat(110) + "操作詳細の最後");
                renderer.appendActivity(2500, List.of(command));
                renderer.appendAssistant("後続の会話本文\n".repeat(250));
                await(display, () -> "web".equals(shell.getData(MODE)), "WebView for collapsible activity");
                Browser browser = (Browser) stack.topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return !!document.querySelector('#log .activity .tools button');
                        """)), "activity header appears");
                drainAcknowledgment(display);
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const action = document.querySelector('#log .activity .tools button');
                        action.focus();
                        action.click();
                        return true;
                        """)), "expand the activity");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelectorAll('#log .activity .tools button').length === 2;
                        """)), "details button appears");
                drainAcknowledgment(display);
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const detail = document.querySelectorAll('#log .activity .tools button')[1];
                        detail.focus();
                        detail.click();
                        return true;
                        """)), "open the detailed command output");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log .activity .prose').textContent.includes('操作詳細の最後');
                        """)), "long output appears");
                drainAcknowledgment(display);
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const collapse = document.querySelector('#log .activity .tools button');
                        collapse.focus({preventScroll: true});
                        collapse.scrollIntoView({block:'center'});
                        const rect = collapse.closest('article').getBoundingClientRect();
                        if (rect.top >= -400 || rect.bottom <= 0) return false;
                        collapse.click();
                        return true;
                        """)), "collapse from the bottom of the expanded card");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const card = document.querySelector('#log .activity');
                        return !card.querySelector('.prose').textContent.includes('操作詳細の最後')
                            && card.querySelectorAll('.tools button').length === 1;
                        """)), "the activity is collapsed");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const card = document.querySelector('#log .activity').getBoundingClientRect();
                        return card.top >= -2 && card.top < innerHeight && card.bottom > 0;
                        """)), "collapsed activity stays in view instead of jumping below it");
                System.out.println("PASS native collapsed activity stays in view");
            }
        } finally {
            shell.dispose();
        }
    }

    @Override public Object start(IApplicationContext context) throws Exception {
        String expected = System.getProperty("codex.web.expect");
        var format = CodexView.class.getDeclaredMethod("boundedOneLine", String.class, int.class);
        format.setAccessible(true);
        for (int prefix : List.of(157, 158, 159, 160)) {
            String input = "漢".repeat(prefix) + "🚀続き";
            String expectedTitle = "漢".repeat(Math.min(prefix, 159)) + (prefix == 157 ? "🚀" : "") + "…";
            check(expectedTitle.equals(format.invoke(null, input, 160)), "legacy history title at " + prefix);
        }
        String exact = "漢".repeat(158) + "🚀";
        check(exact.equals(format.invoke(null, exact, 160)), "a complete emoji within the title limit stays visible");
        System.out.println("PASS native legacy history title Unicode boundary");
        Display display = new Display();
        try {
            int historyOpens = Integer.getInteger("codex.web.historyOpens", 0);
            if (historyOpens > 0) {
                NativeHistoryTabsAcceptance.checkRepeatedOpen(display, historyOpens);
                System.out.println("PASS native transcript: " + expected);
                return EXIT_OK;
            }
            if (Boolean.getBoolean("codex.web.omitFont")) {
                checkOptionalFontNotInstalled(display);
                System.out.println("PASS native transcript: " + expected + " (without optional font)");
                return EXIT_OK;
            }
            check(WebTranscriptFonts.available(), "font bundle present in the full installation");
            checkFramedChangedFiles(display, expected);
            if (System.getenv("CODEX_FILE_FRAME_SCREENSHOTS_ONLY") != null) {
                System.out.println("PASS native transcript: " + expected);
                return EXIT_OK;
            }
            if ("web".equals(expected)) checkSplitTableColumns(display);
            var preferences = CodexPlugin.requireDefault().getPreferenceStore();
            check(preferences.getBoolean(PREF), "fresh workspace defaults to WebView enabled");
            NativeEmptyHistoryAcceptance.check(display, expected);
            NativeHistoryTabsAcceptance.checkTabs(display);
            check(preferences.getBoolean(FONT), "fresh workspace defaults to the bundled font");
            checkAppearanceCache(display);
            checkViewIcon();
            if ("web".equals(expected)) checkNamedBlocks(display);
            checkToolbar(display);
            if ("web".equals(expected)) checkHiddenView(display);
            checkFontPreference(display);
            checkPreferenceDependencies(display);
            if ("web".equals(expected)) checkSelectionOnCompletion(display);
            checkDisplayPreferencesKeepApproval(display);
            preferences.setValue(PREF, false);
            checkHistoryComposerGate(display);
            exercise(display, "off");
            preferences.setToDefault(PREF);
            if ("web".equals(expected)) checkCopyTallTable(display);
            exercise(display, expected);
            checkHistoryOperations(display, expected);
            checkHistoryDialog(display, expected);
            checkHistoryOwnerDisposal(display);
            if ("web".equals(expected)) {
                thresholds(display);
                checkStreamingFocus(display);
                checkMessageClipboard(display);
                checkSoleCode(display);
            }
            check(preferences.getBoolean(PREF), "startup fallback must not rewrite the preference");
            if ("web".equals(expected)) checkLastHistoryTab(display);
            exercise(display, "fallback".equals(expected) ? "blocked" : "reopened");
            if ("fallback".equals(expected)) checkBlockedRuntimeHint(display);
            preferences.setValue(PREF, false);
            if ("web".equals(expected)) NativePagedFileLinkAcceptance.verify(display);
            checkPreference(display, expected, true);
            if ("web".equals(expected)) NativeHorizontalViewportAcceptance.verify(display);
            checkPreference(display, expected, false);
            checkObsoleteProjection(display);
            if ("web".equals(expected)) checkFindClipboard(display);
            System.out.println("PASS native transcript: " + expected);
            return EXIT_OK;
        } finally {
            display.dispose();
        }
    }

    private static void checkAppearanceCache(Display display) throws Exception {
        Shell shell = new Shell(display);
        var preferences = CodexPlugin.requireDefault().getPreferenceStore();
        boolean previousWeb = preferences.getBoolean(PREF);
        boolean previousFont = preferences.getBoolean(FONT);
        preferences.setValue(PREF, false);
        Color dark = new Color(display, 8, 10, 12);
        Color light = new Color(display, 250, 251, 253);
        try {
            Composite host = new Composite(shell, SWT.NONE);
            host.setLayout(new StackLayout());
            StyledText text = new StyledText(host, SWT.MULTI | SWT.WRAP);
            try (var renderer = new ChatTranscriptRenderer(text, null, null);
                 var web = WebTranscriptControl.install(host, text, renderer)) {
                var theme = WebTranscriptControl.class.getDeclaredMethod("theme");
                theme.setAccessible(true);
                text.setBackground(light);
                var first = (Map<?, ?>) theme.invoke(web);
                check(!Boolean.TRUE.equals(first.get("dark")), "first snapshot publishes theme");
                check(theme.invoke(web) == first, "unchanged theme reuses its immutable data");

                text.setBackground(dark);
                var darkTheme = (Map<?, ?>) theme.invoke(web);
                check(Boolean.TRUE.equals(darkTheme.get("dark")) && !first.get("background").equals(darkTheme.get("background")),
                        "widget palette change invalidates cached theme");
                var font = text.getFont().getFontData()[0];
                font.setHeight(font.getHeight() + 3);
                renderer.applyFont(font.toString());
                var resized = (Map<?, ?>) theme.invoke(web);
                check(!darkTheme.get("fontPt").equals(resized.get("fontPt"))
                                && !darkTheme.get("codePt").equals(resized.get("codePt")),
                        "body and code font changes invalidate cached font metrics");

                preferences.setValue(FONT, !previousFont);
                var toggled = (Map<?, ?>) theme.invoke(web);
                check(Boolean.valueOf(!previousFont).equals(toggled.get("bundledFont")),
                        "bundled font preference invalidates appearance");
                var labels = WebTranscriptControl.class.getDeclaredMethod("labels", UiLanguage.class);
                labels.setAccessible(true);
                var en = (Map<?, ?>) labels.invoke(web, UiLanguage.ENGLISH);
                check(labels.invoke(web, UiLanguage.ENGLISH) == en, "unchanged translation is reused");
                var ja = (Map<?, ?>) labels.invoke(web, UiLanguage.JAPANESE);
                check(!en.get("copyCode").equals(ja.get("copyCode")), "language change translates labels");
                check(en.equals(labels.invoke(web, UiLanguage.ENGLISH)), "switching language back restores labels");
            }
        } finally {
            shell.dispose();
            light.dispose();
            dark.dispose();
            preferences.setValue(FONT, previousFont);
            preferences.setValue(PREF, previousWeb);
        }
        System.out.println("PASS native appearance: reuse, colors, fonts and locale");
    }

    /** Load the packaged view registration through JFace/SWT without starting Codex. */
    /** Exercise actual checkbox toggles within the currently loaded 70-item history. */
    private static void checkRenderedToOriginal(Display display, String expected, ThreadHistoryDialog dialog,
            jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive archive) throws Exception {
        var body = (HistoryConversation) field(dialog, "body").get(dialog);
        var host = (Composite) field(body, "host").get(body);
        var source = (StyledText) field(body, "source").get(body);
        var rendered = (StyledText) field(body, "transcript").get(body);
        var original = (Button) field(body, "original").get(body);
        var turns = (org.eclipse.swt.widgets.Table) field(dialog, "turns").get(dialog);
        turns.setSelection(2);
        turns.notifyListeners(SWT.Selection, new Event());
        await(display, () -> rendered.getText().contains("履歴-0!") && rendered.getText().contains("履歴-69!"),
                "older multi-item history displayed");
        int chosen = "web".equals(expected) ? 48 : 42;
        String marker = "履歴-" + chosen + "!";
        int offset = archive.readConversation("many", 0, false).parts().stream()
                .filter(part -> part.text().equals(marker)).findFirst().orElseThrow().offset();
        int line = source.getLineAtOffset(offset);
        Browser browser = null;
        if ("web".equals(expected)) {
            var jump = (org.eclipse.swt.widgets.Combo) field(dialog, "itemJump").get(dialog);
            jump.select(45);
            jump.notifyListeners(SWT.Selection, new Event());
            await(display, () -> "web".equals(host.getData(MODE)), "WebView opened later history items");
            browser = (Browser) ((StackLayout) host.getLayout()).topControl;
            Browser view = browser;
            await(display, () -> Boolean.TRUE.equals(view.evaluate("""
                    return document.querySelector('#log article.assistant .prose')?.textContent === '履歴-45!';
                    """)), "later WebView window of the same history page");
            drainAcknowledgment(display);
            view.evaluate("""
                    window.codexTranscript.find();
                    const query = document.getElementById('query');
                    query.value = '履歴-48!';
                    query.dispatchEvent(new Event('input', {bubbles: true}));
                    const row = Array.from(document.querySelectorAll('#log .assistant'))
                        .find(a => a.textContent.includes('履歴-48!'));
                    const search = document.getElementById('find');
                    window.scrollBy(0, row.getBoundingClientRect().top - search.getBoundingClientRect().bottom - 1);
                    return true;
                    """);
            await(display, () -> historyMatchVisible(view), "mid-window history match visible with Find open");
        } else {
            int position = rendered.getText().indexOf(marker);
            check(position >= 0, "SWT includes the old history item");
            rendered.setTopIndex(rendered.getLineAtOffset(position));
        }
        int expectedLine = line;
        for (int i = 0; i < 2; i++) {
            original.setSelection(true);
            original.notifyListeners(SWT.Selection, new Event());
            check(source.getTopIndex() == expectedLine, "original stays on item " + chosen
                    + " after toggle, expected line " + expectedLine + " but was " + source.getTopIndex());
            if (i == 0 && browser == null) {
                source.setTopIndex(line + 1);
                expectedLine = source.getTopIndex();
                check(source.getLine(expectedLine).contains(marker), "read farther within the same raw item");
            }
            original.setSelection(false);
            original.notifyListeners(SWT.Selection, new Event());
            check(((StackLayout) body.getLayout()).topControl == host, "toggle returns to rendered history");
            if (browser != null) {
                Browser view = browser;
                await(display, () -> historyMatchVisible(view), "round trip retains WebView scroll and Find result");
            }
        }
        turns.setSelection(1);
        turns.notifyListeners(SWT.Selection, new Event());
        await(display, () -> rendered.getText().contains("東京"), "return to the original history turn");
        System.out.println("PASS native rendered/original history round trips");
    }

    private static boolean historyMatchVisible(Browser view) {
        return Boolean.TRUE.equals(view.evaluate("""
                const find = document.getElementById('find');
                const floor = find.getBoundingClientRect().bottom;
                const visible = Array.from(document.querySelectorAll('#log article.assistant'))
                    .find(a => a.getBoundingClientRect().bottom > floor);
                return !find.hidden && document.getElementById('query').value === '履歴-48!'
                    && document.getElementById('count').textContent === '1 / 1'
                    && visible?.textContent.includes('履歴-48!');
                """));
    }

    private static void checkViewIcon() {
        var view = Arrays.stream(Platform.getExtensionRegistry().getConfigurationElementsFor("org.eclipse.ui.views"))
                .filter(element -> "jp.updateit.editroom.mcchappy.ui.views.mcchappy".equals(element.getAttribute("id")))
                .findFirst().orElseThrow();
        String icon = view.getAttribute("icon");
        check("icons/codex-view.svg".equals(icon), "Codex view declares its custom SVG");
        var bundle = Platform.getBundle(view.getContributor().getName());
        check("MC-Chappy".equals(view.getAttribute("name")), "view displays the short product name");
        check(CodexPlugin.PLUGIN_ID.equals(bundle.getSymbolicName()), "view belongs to the new product bundle");
        check(CodexView.class.getName().equals(view.getAttribute("class")),
                "the registered view uses the renamed Java class");
        check(CodexPlugin.requireDefault().getStateLocation().lastSegment().equals(CodexPlugin.PLUGIN_ID),
                "workspace state is under the new product bundle only");
        System.out.println("PASS native MC-Chappy view registration and workspace state");
        var url = FileLocator.find(bundle, new Path(icon));
        check(url != null, "Codex view icon is packaged");
        var descriptor = ImageDescriptor.createFromURL(url);
        for (int zoom : new int[] {100, 200}) {
            var data = descriptor.getImageData(zoom);
            int size = 16 * zoom / 100;
            check(data != null && data.width == size && data.height == size,
                    "Codex view SVG renders at " + zoom + "%");
            boolean hasInk = false;
            for (int y = 0; y < size && !hasInk; y++) {
                for (int x = 0; x < size; x++) {
                    if (data.getAlpha(x, y) == 255) {
                        hasInk = true;
                        break;
                    }
                }
            }
            check(hasInk && data.getAlpha(0, 0) == 0, "Codex view SVG is drawn with transparency");
        }
        System.out.println("PASS native view icon: SVG at 100% and 200%");
    }

    /** Exercise the real toolbar and its history listener without connecting to Codex. */
    private static void checkNamedBlocks(Display display) {
        Shell host = new Shell(display);
        try {
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(660, 450);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                host.open();
                renderer.appendAssistant("""
                        ~~~java
                        int first = 1;
                        ~~~

                        ~~~java
                        int second = 2;
                        ~~~

                        A|B
                        ---|---
                        第一|1

                        C|D
                        ---|---
                        第二|2
                        """);
                await(display, () -> "web".equals(host.getData(MODE)), "named block fixture paint");
                Browser browser = (Browser) stack.topControl;
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const buttons = Array.from(document.querySelectorAll('.bar button'));
                        const names = buttons.map(button => button.getAttribute('aria-label') || button.textContent);
                        const tables = Array.from(document.querySelectorAll('.clip'));
                        return buttons.length === 4 && new Set(names).size === 4
                            && buttons.every((button, i) => names[i].startsWith(button.title) && button.querySelector('svg'))
                            && tables.length === 2 && tables.every(table => table.getAttribute('role') === 'region')
                            && new Set(tables.map(table => table.getAttribute('aria-label'))).size === 2;
                        """)), "distinct names without replacing the visible copy label");
                System.out.println("PASS native distinct names for repeated code and table copy actions");
            }
        } finally {
            host.dispose();
        }
    }

    private static void checkToolbar(Display display) throws ReflectiveOperationException {
        Shell shell = new Shell(display);
        try {
            Composite root = new Composite(shell, SWT.NONE);
            root.setLayout(new GridLayout(1, false));
            CodexView view = new CodexView();
            var createToolbar = CodexView.class.getDeclaredMethod("createToolbar", Composite.class);
            createToolbar.setAccessible(true);
            createToolbar.invoke(view, root);
            Button history = (Button) viewField("historyToggleButton").get(view);
            Control filter = (Control) viewField("historyFilterCombo").get(view);
            Control refresh = (Control) viewField("historyRefreshButton").get(view);
            Label scope = (Label) viewField("projectScopeLabel").get(view);
            scope.setText("Workspace Project");
            Composite toolbar = history.getParent();
            Composite bar = toolbar.getParent();
            SashForm sash = new SashForm(root, SWT.HORIZONTAL);
            sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
            Composite historyPane = new Composite(sash, SWT.NONE);
            Composite chatPane = new Composite(sash, SWT.NONE);
            sash.setMaximizedControl(chatPane);
            viewField("mainSash").set(view, sash);
            viewField("chatPane").set(view, chatPane);
            shell.setSize(1500, 550);
            shell.open();
            root.setSize(1500, 500);
            root.layout(true, true);
            await(display, () -> bar.getSize().x >= 1400, "wide toolbar layout");
            int wideHeight = toolbar.getSize().y;
            boolean changedHeight = false;
            for (int width : new int[] {300, 370, 420, 500, 1500}) {
                root.setSize(width, 500);
                root.layout(true, true);
                await(display, () -> Math.abs(bar.getSize().x - width) <= 20, "toolbar resized");
                check(!filter.getVisible() && !refresh.getVisible(), "history controls initially hidden");
                int defaultHeight = toolbar.getSize().y;
                check(width != 300 || defaultHeight > wideHeight,
                        "narrow toolbar wraps: " + toolbar.getBounds() + ", wide height " + wideHeight);
                checkToolbarBounds(toolbar);
                history.setSelection(true);
                history.notifyListeners(SWT.Selection, new Event());
                drainAcknowledgment(display);
                check(filter.getVisible() && refresh.getVisible(), "history controls shown");
                check(historyPane.getBounds().y == chatPane.getBounds().y, "history and chat aligned");
                checkToolbarBounds(toolbar);
                changedHeight |= toolbar.getSize().y != defaultHeight;
                history.setSelection(false);
                history.notifyListeners(SWT.Selection, new Event());
                drainAcknowledgment(display);
                check(!filter.getVisible() && !refresh.getVisible() && toolbar.getSize().y == defaultHeight,
                        "closing history restores toolbar height");
            }
            check(changedHeight, "history recomputes wrapping in the parent layout");
            root.setSize(320, 500);
            root.layout(true, true);
            scope.setText("Very-long-project-name-".repeat(18));
            scope.requestLayout();
            drainAcknowledgment(display);
            checkToolbarBounds(toolbar);

            var textColor = CodexView.class.getDeclaredMethod("gaugeTextColor", Color.class);
            textColor.setAccessible(true);
            for (int gray : new int[] {32, 120, 245}) {
                Color background = new Color(gray, gray, gray);
                try {
                    check(textColor.invoke(null, background).equals(gray < 117 ? SWT.COLOR_WHITE : SWT.COLOR_BLACK),
                            "gauge text contrast at gray " + gray);
                } finally {
                    background.dispose();
                }
            }
            System.out.println("PASS native toolbar: responsive history and gauge contrast");
        } finally {
            shell.dispose();
        }
    }

    @SuppressWarnings("unchecked")
    private static void checkObsoleteProjection(Display display) throws Exception {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        boolean previous = store.getBoolean(PREF);
        store.setValue(PREF, false);
        Shell shell = new Shell(display);
        try {
            Composite host = new Composite(shell, SWT.NONE);
            host.setLayout(new StackLayout());
            StyledText text = new StyledText(host, SWT.MULTI | SWT.WRAP);
            try (var renderer = new ChatTranscriptRenderer(text, null, null);
                    var control = WebTranscriptControl.install(host, text, renderer)) {
                var paging = (WebTranscriptPaging) field(control, "paging").get(control);
                var actions = (Map<String, Runnable>) field(control, "actions").get(control);
                var cache = field(paging, "cache");
                var displayed = field(control, "displayedActions");
                var waiting = field(control, "waiting");
                var epoch = field(control, "epoch");
                renderer.appendAssistant("長い保存済み回答。詳細説明と参照先 src/Example.java:42 \n".repeat(40_000)
                        + "終端");
                paging.project(new HashMap<>(), actions);
                check(!actions.isEmpty() && !((Map<?, ?>) cache.get(paging)).isEmpty(), "fixture publishes copy actions");
                displayed.set(control, Map.copyOf(actions));
                epoch.setLong(control, renderer.displayEpoch());

                // Model the interval before an ACK on a busy or suspended browser.
                field(control, "ready").setBoolean(control, true);
                waiting.setBoolean(control, true);
                control.displayChanged();
                check(!actions.isEmpty() && !((Map<?, ?>) cache.get(paging)).isEmpty(),
                        "updates in the same conversation must keep the in-flight row");
                renderer.clear();
                check(actions.isEmpty() && ((Map<?, ?>) cache.get(paging)).isEmpty()
                                && ((Map<?, ?>) displayed.get(control)).isEmpty(),
                        "switching conversations releases old Java rows and actions before ACK");
                check(waiting.getBoolean(control) && epoch.getLong(control) != renderer.displayEpoch(),
                        "the browser still owns its previous delivery and ACK");
            }
        } finally {
            shell.dispose();
            store.setValue(PREF, previous);
        }
        System.out.println("PASS native projection lifetime: old rows released before ACK");
    }

    private static void checkSelectionOnCompletion(Display display) {
        Shell host = new Shell(display);
        Clipboard clipboard = new Clipboard(display);
        try {
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(660, 450);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                String selected = "東京🚀とe\u0301";
                String head = "先頭: " + selected + "\n";
                host.open();
                renderer.beginStreaming(Role.ASSISTANT, "Codex");
                renderer.appendStreaming(Role.ASSISTANT, "Codex", head);
                await(display, () -> "web".equals(host.getData(MODE)), "copy selection fixture paint");
                Browser browser = (Browser) stack.topControl;
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const phrase = %s;
                        const node = document.querySelector('article.assistant .prose')?.firstChild;
                        const start = node?.data.indexOf(phrase) ?? -1;
                        if (start < 0) return false;
                        const selection = window.getSelection();
                        selection.setBaseAndExtent(node, start + phrase.length, node, start);
                        return selection.toString() === phrase;
                        """.formatted(MiniJson.stringify(selected)))), "select a mixed-script phrase backward");
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "さいごの追記");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('article.assistant .prose')?.textContent.includes('追記');
                        """)), "append another delta with a selection");
                check(selected.equals(browser.evaluate("return window.getSelection().toString();")),
                        "selection survives an append");
                renderer.finishStreaming(Role.ASSISTANT, "Codex",
                        head + "\n~~~java\nint count = 2;\n~~~\n");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return !!document.querySelector('article.assistant pre code');
                        """)), "authoritative Markdown paint");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const selection = window.getSelection();
                        return selection.toString() === %s && selection.anchorOffset > selection.focusOffset;
                        """.formatted(MiniJson.stringify(selected)))), "selection survives completion with the same direction");
                // CI uses an isolated X display and these generated test characters.
                control.copy(false);
                await(display, () -> selected.equals(clipboard.getContents(TextTransfer.getInstance())),
                        "exact Japanese, emoji and combining characters after completion");
                System.out.println("PASS native streaming selection and copy after completion");
            }
        } finally {
            clipboard.dispose();
            host.dispose();
        }
    }

    private static Field viewField(String name) throws NoSuchFieldException {
        Field field = CodexView.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** Real SWT controls with a terminal preflight; this fixture never sends a request. */
    private static void checkHistoryComposerGate(Display display) throws Exception {
        Shell shell = new Shell(display);
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        boolean web = store.getBoolean(PREF);
        store.setValue(PREF, false);
        var view = new CodexView();
        var service = new CodexUiService(() -> new jp.updateit.editroom.mcchappy.core.ProjectScope(null, List.of(), false));
        try (service) {
            shell.setSize(600, 530);
            var menu = new org.eclipse.jface.action.MenuManager();
            var bars = (org.eclipse.ui.IActionBars) java.lang.reflect.Proxy.newProxyInstance(
                    org.eclipse.ui.IActionBars.class.getClassLoader(), new Class<?>[] {org.eclipse.ui.IActionBars.class},
                    (proxy, method, arguments) -> method.getName().equals("getMenuManager") ? menu : null);
            var site = (org.eclipse.ui.IViewSite) java.lang.reflect.Proxy.newProxyInstance(
                    org.eclipse.ui.IViewSite.class.getClassLoader(), new Class<?>[] {org.eclipse.ui.IViewSite.class},
                    (proxy, method, arguments) -> switch (method.getName()) {
                        case "getActionBars" -> bars;
                        case "getShell" -> shell;
                        default -> null;
                    });
            view.init(site);
            viewField("rootControl").set(view, shell);
            viewField("uiDisplay").set(view, display);
            viewField("uiScheduler").set(view, new SwtUiScheduler(display, () -> !shell.isDisposed()));
            viewField("uiTheme").set(view, new CodexUiTheme(shell));
            viewField("autoScrollButton").set(view, new Button(shell, SWT.CHECK));
            viewField("fileChanges").set(view, new FileChangeSupport());
            viewField("service").set(view, service);
            var noConnection = new java.util.concurrent.CompletableFuture<Void>();
            field(service, "connecting").set(service, noConnection);
            var create = CodexView.class.getDeclaredMethod("createChatPane", Composite.class);
            create.setAccessible(true);
            create.invoke(view, shell);
            var prompt = (org.eclipse.swt.widgets.Text) viewField("prompt").get(view);
            var status = (Label) viewField("status").get(view);
            var send = (Button) viewField("sendButton").get(view);
            var attachments = (org.eclipse.swt.widgets.Table) viewField("attachmentsTable").get(view);
            String draft = "通常の未送信入力";
            prompt.setText(draft);
            var add = CodexView.class.getDeclaredMethod("addAttachment", EclipseContextResolver.Attachment.class);
            add.setAccessible(true);
            add.invoke(view, new EclipseContextResolver.Attachment("Fixture", "in-memory context only"));
            attachments.setSelection(0);
            viewField("resumedPlanText").set(view, "Plan of an older conversation");
            shell.open();

            // Stop any activation at the first safe preflight check. There is
            // no worker, protocol request, approval or command execution.
            var terminal = (java.util.concurrent.atomic.AtomicBoolean) viewField("threadMaintenanceBusy").get(view);
            terminal.set(true);
            var load = CodexView.class.getDeclaredMethod("openHistoryThread", String.class);
            load.setAccessible(true);
            load.invoke(view, "offline-history-fixture");
            check(!send.isEnabled() && status.getText().equals("Loading saved thread"),
                    "real history reload has disabled sending");
            Event key = new Event();
            key.keyCode = SWT.CR;
            key.stateMask = SWT.MOD1;
            prompt.notifyListeners(SWT.KeyDown, key);
            check(status.getText().equals("Loading saved thread"),
                    "Ctrl/Cmd+Enter must not enter send preflight while history reload is pending");
            send.notifyListeners(SWT.Selection, new Event());
            check(status.getText().equals("Loading saved thread") && prompt.getText().equals(draft)
                    && attachments.getSelectionIndex() == 0 && attachments.getItemCount() == 1,
                    "disabled selection, ordinary draft and selected local context stay intact");

            var newThread = CodexView.class.getDeclaredMethod("newThread");
            newThread.setAccessible(true);
            newThread.invoke(view);
            noConnection.completeExceptionally(new IllegalStateException("Reply from the older history fixture"));
            drainAcknowledgment(display);
            check(send.isEnabled() && prompt.getText().equals(draft) && attachments.getItemCount() == 1
                    && viewField("resumedPlanText").get(view) == null && !service.isConnected(),
                    "new-thread selection detaches the prior history and keeps the unsent composer");
            String safeTerminal = "Thread maintenance is in progress; send after it completes.";
            status.setText("Ready");
            prompt.notifyListeners(SWT.KeyDown, key);
            check(status.getText().equals(safeTerminal), "enabled keyboard action reaches the safe terminal");
            // setStatus caches the previous rendered text; use a fresh label
            // before checking independently that the click takes the same path.
            viewField("renderedStatusText").set(view, null);
            status.setText("Ready");
            send.notifyListeners(SWT.Selection, new Event());
            check(status.getText().equals(safeTerminal), "enabled click reaches the same terminal");
            checkComposerPickers(display, view);
            System.out.println("PASS native send gate: history reload, keyboard, click, draft and selected context");
        } finally {
            view.dispose();
            shell.dispose();
            store.setValue(PREF, web);
        }
    }

    /** Every choice must be readable when there is room; a narrow view wraps and never overflows. */
    private static void checkComposerPickers(Display display, CodexView view) throws ReflectiveOperationException {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        String model = store.getString(PreferenceConstants.LAST_USED_MODEL);
        String effort = store.getString(PreferenceConstants.LAST_USED_EFFORT);
        var chat = (Composite) viewField("chatPane").get(view);
        var applyFont = CodexView.class.getDeclaredMethod("applyUiFont");
        applyFont.setAccessible(true);
        var applyThread = CodexView.class.getDeclaredMethod("applyThreadSettings", String.class, String.class);
        applyThread.setAccessible(true);
        try {
            int wideHeight = 0;
            for (int width : new int[] {1100, 420, 260}) {
                chat.setBounds(0, 0, width, 500);
                applyThread.invoke(view, "short", "low");
                applyFont.invoke(view);
                chat.layout(true, true);
                drainAcknowledgment(display);
                int before = ((Combo) viewField("modelCombo").get(view)).getSize().x;
                // The catalog arrives after the first layout, so the row must follow it by itself.
                applyThread.invoke(view, "gpt-model-with-a-long-name-and-extended-context", "medium");
                drainAcknowledgment(display);
                Composite row = null;
                for (String name : List.of("modeCombo", "modelCombo", "effortCombo")) {
                    var picker = (Combo) viewField(name).get(view);
                    row = picker.getParent();
                    var bounds = picker.getBounds();
                    int available = row.getClientArea().width;
                    int text = 0;
                    var gc = new org.eclipse.swt.graphics.GC(picker);
                    try {
                        for (String item : picker.getItems()) text = Math.max(text, gc.textExtent(item).x);
                    } finally {
                        gc.dispose();
                    }
                    int natural = picker.computeSize(SWT.DEFAULT, SWT.DEFAULT).x;
                    check(natural > text && bounds.width >= Math.min(natural, available),
                            name + " fits its longest choice at " + width + ": " + bounds + ", text " + text
                                    + ", natural " + natural + ", available " + available);
                    check(bounds.x >= 0 && bounds.x + bounds.width <= available,
                            name + " stays inside the composer at " + width + ": " + bounds + ", available " + available);
                }
                if (width == 1100) {
                    check(((Combo) viewField("modelCombo").get(view)).getSize().x > before,
                            "the model picker grows with a longer catalog");
                    wideHeight = row.getSize().y;
                } else {
                    check(row.getSize().y > wideHeight, "narrow composer settings wrap");
                }
            }
            System.out.println("PASS native composer pickers: longest choice, catalog change and narrow wrapping");
        } finally {
            store.setValue(PreferenceConstants.LAST_USED_MODEL, model);
            store.setValue(PreferenceConstants.LAST_USED_EFFORT, effort);
        }
    }

    private static void checkLongAnswerUnderSearch(Display display) {
        Shell shell = new Shell(display);
        try {
            StackLayout stack = new StackLayout();
            shell.setLayout(stack);
            shell.setSize(440, 390);
            StyledText text = new StyledText(shell, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            stack.topControl = text;
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(shell, text, renderer)) {
                shell.open();
                await(display, () -> "web".equals(shell.getData(MODE)), "WebView for open-search continuation");
                Browser browser = (Browser) stack.topControl;
                renderer.appendAssistant("先頭" + "あ".repeat(12_345) + "検索中の末尾");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const part = document.querySelector('#log article.assistant .prose')?.textContent;
                        return !!part && part.startsWith('先頭') && !part.endsWith('検索中の末尾');
                        """)), "initial part of the answer with page search");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        window.codexTranscript.find();
                        const query = document.querySelector('#query');
                        query.value = '先頭';
                        query.dispatchEvent(new Event('input'));
                        return document.querySelector('#count').textContent === '1 / 1';
                        """)), "leave the page search open while reading the next part");
                drainAcknowledgment(display);
                clickPart(browser, "laterPart");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log article.assistant .prose')?.textContent.endsWith('検索中の末尾');
                        """)), "continuation with the search still open");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const search = document.querySelector('#find');
                        const heading = document.querySelector('#log article.assistant h2');
                        const box = heading.getBoundingClientRect();
                        return !search.hidden && document.activeElement === heading.closest('article')
                            && box.top >= search.getBoundingClientRect().bottom - 1
                            && heading.contains(document.elementFromPoint(box.left + 1, box.top + 1));
                        """)), "long-answer continuation title remains visible below the open search");
                System.out.println("PASS native long-answer focus below the open search");
            }
        } finally {
            shell.dispose();
        }
    }

    private static void checkToolbarBounds(Composite toolbar) {
        var area = toolbar.getClientArea();
        for (Control control : toolbar.getChildren()) {
            if (!control.getVisible()) continue;
            var bounds = control.getBounds();
            check(bounds.x >= 0 && bounds.y >= 0 && bounds.x + bounds.width <= area.width
                    && bounds.y + bounds.height <= area.height,
                    "toolbar control fits: " + control + " " + bounds + " in " + area);
        }
    }

    private static void checkFindClipboard(Display display) {
        class Client implements TranscriptBrowserSession.Client {
            boolean ready, painted;
            String copied;
            @Override public void ready() { ready = true; }
            @Override public void acknowledged() { painted = true; }
            @Override public void resync() { throw new AssertionError("unexpected find fixture resync"); }
            @Override public void failed(String reason) { throw new AssertionError("find fixture: " + reason); }
            @Override public void event(Map<String, Object> event) {
                if ("copy".equals(event.get("type"))) copied = (String) event.get("text");
            }
        }
        Shell shell = new Shell(display);
        shell.setSize(640, 450);
        shell.open();
        Client client = new Client();
        try (var session = new TranscriptBrowserSession(shell, false, client)) {
            session.start();
            await(display, () -> client.ready, "find fixture ready");
            session.render(1, bytePacket(1024));
            await(display, () -> client.painted, "find fixture paint");
            Browser browser = session.browser();
            // Exercise the same commands as the Workbench Edit menu; the
            // fixture Client captures the event without writing a real clipboard.
            browser.setBounds(shell.getClientArea());
            browser.setVisible(true);
            browser.setFocus();
            session.find();
            await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                    "return document.activeElement.id === 'query';")), "find field focus");
            check(Boolean.TRUE.equals(browser.evaluate("""
                    const query = document.getElementById('query');
                    query.value = '検索🚀の一部';
                    query.setSelectionRange(2, 4);
                    return query.selectionStart === 2 && query.selectionEnd === 4;
                    """)), "set query selection");
            session.copy(true);
            await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                    const query = document.getElementById('query');
                    return query.selectionStart === 0 && query.selectionEnd === query.value.length;
                    """)), "select all in find field");
            browser.evaluate("document.getElementById('query').setSelectionRange(2, 4); return true;");
            session.copy(false);
            await(display, () -> "🚀".equals(client.copied), "copy only selected query characters");
            System.out.println("PASS native find field copy and select all");
        } finally {
            shell.dispose();
        }
    }

    private static Field field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void checkNarrowHistory(ThreadHistoryDialog dialog, HistoryConversation body) throws Exception {
        var shell = dialog.getShell();
        var conversation = body.getParent();
        var sash = (SashForm) conversation.getParent().getParent();
        var originalSize = shell.getSize();
        var weights = sash.getWeights();
        try {
            shell.setSize(880, 650);
            await(shell.getDisplay(), () -> sash.getClientArea().width <= 880, "resized history shell");
            var controls = new java.util.ArrayList<Control>();
            for (String key : List.of("itemJump", "replay", "fold", "pageLabel", "previous", "next")) {
                controls.add((Control) field(dialog, key).get(dialog));
            }
            controls.add((Control) field(body, "original").get(body));
            int minimum = Integer.MAX_VALUE, maximum = 0;
            for (int left : new int[] {74, 67, 39}) {
                sash.setWeights(left, 100 - left);
                shell.layout(true, true);
                await(shell.getDisplay(), () -> Math.abs(conversation.getClientArea().width
                        - sash.getClientArea().width * (100 - left) / 100) <= 25,
                        "history pane matches the requested sash weight " + left);
                drainAcknowledgment(shell.getDisplay());
                var area = conversation.getClientArea();
                minimum = Math.min(minimum, area.width);
                maximum = Math.max(maximum, area.width);
                for (var control : controls) {
                    var rect = shell.getDisplay().map(control.getParent(), conversation, control.getBounds());
                    check(rect.width > 0 && rect.x >= 0 && rect.x + rect.width <= area.width
                            && rect.y >= 0 && rect.y + rect.height <= body.getBounds().y,
                            "history control fits above the conversation: " + control + " " + rect + " in " + area);
                }
            }
            check(minimum < 250 && maximum > 500, "history tested on narrow and wide panes: " + minimum + "–" + maximum);
            System.out.println("PASS native narrow history controls: " + minimum + "–" + maximum + " px");
        } finally {
            sash.setWeights(weights);
            shell.setSize(originalSize);
            shell.layout(true, true);
        }
    }

    /** Supply synthetic, already-downloaded history; use the real dialog and its SWT listeners. */
    private static void checkHistoryDialog(Display display, String expected) throws Exception {
        checkCancelledHistoryLoad(display);
        Shell parent = new Shell(display);
        var dialog = new ThreadHistoryDialog(parent, null, new FileChangeSupport(), "example", null, null, true, false);
        try (var archive = new jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive()) {
            parent.open();
            dialog.open();
            var reload = (Button) field(dialog, "reload").get(dialog);
            await(display, reload::getEnabled, "offline history load");
            var user = Map.of("type", "userMessage", "content", List.of(Map.of("type", "text", "text", "見積もり")));
            var reply = Map.of("type", "agentMessage", "text", FINAL);
            archive.append(new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(List.of(
                    Map.of("id", "many", "items", java.util.stream.IntStream.range(0, 70)
                            .mapToObj(i -> Map.of("type", "agentMessage", "text", "履歴-" + i + "!")).toList()),
                    Map.of("id", "old", "items", List.of(user, reply)),
                    Map.of("id", "new", "items", List.of(Map.of("type", "agentMessage", "text", "最新")))), null));
            archive.append(new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(List.of(
                    Map.of("id", "old", "items", List.of(Map.of("type", "agentMessage", "text", "続き")))), null, true));
            field(dialog, "archive").set(dialog, archive);
            var refresh = ThreadHistoryDialog.class.getDeclaredMethod("refreshAll");
            refresh.setAccessible(true);
            refresh.invoke(dialog);
            var turns = (org.eclipse.swt.widgets.Table) field(dialog, "turns").get(dialog);
            var body = (HistoryConversation) field(dialog, "body").get(dialog);
            var source = (StyledText) field(body, "source").get(body);
            var original = (Button) field(body, "original").get(body);
            await(display, () -> source.getText().contains("最新"), "selected newest turn");
            var current = field(body, "current");
            check(((HistoryConversation.Page) current.get(body)).items() == null
                            && field(body, "host").get(body) == null,
                    "opening Changes must not render the Conversation page");
            var tabs = (org.eclipse.swt.custom.CTabFolder) field(dialog, "tabs").get(dialog);
            tabs.setSelection(0);
            await(display, () -> body.getLayout() instanceof StackLayout stack && stack.topControl != source,
                    "opening Conversation prepares its first page");
            turns.setSelection(1);
            turns.notifyListeners(SWT.Selection, new Event());
            checkHistoryLoading(display, body, source, original, "最新");
            await(display, () -> source.getText().contains("見積もり"), "selected older turn");
            checkNarrowHistory(dialog, body);
            var stack = (StackLayout) body.getLayout();
            var host = (Composite) stack.topControl;
            var transcript = (StyledText) field(body, "transcript").get(body);
            check(!original.getSelection() && transcript.getText().contains("東京")
                    && !transcript.getText().contains("~~~java") && !transcript.getText().contains("最新"),
                    "history uses the conversation Markdown renderer");
            checkRenderedToOriginal(display, expected, dialog, archive);
            if ("web".equals(expected)) {
                await(display, () -> "web".equals(host.getData(MODE)), "history WebView paint");
                Browser browser = (Browser) ((StackLayout) host.getLayout()).topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log td')?.textContent === '東京'
                            && document.querySelector('#log pre code .keyword')?.textContent === 'int'
                            && !document.getElementById('log').textContent.includes('最新');
                        """)), "selected history Markdown table and highlighted Java");
            }
            turns.notifyListeners(SWT.Selection, new Event());
            check(source.getText().contains("見積もり"), "reselecting the same page must not clear its display");
            var jump = (org.eclipse.swt.widgets.Combo) field(dialog, "itemJump").get(dialog);
            jump.select(2);
            jump.notifyListeners(SWT.Selection, new Event());
            checkHistoryLoading(display, body, source, original, "見積もり");
            await(display, () -> transcript.getText().contains("続き") && !transcript.getText().contains("東京"),
                    "jump into a continued history page");
            var previous = (Button) field(dialog, "previous").get(dialog);
            previous.notifyListeners(SWT.Selection, new Event());
            checkHistoryLoading(display, body, source, original, "続き");
            await(display, () -> transcript.getText().contains("東京"), "return to the previous page");
            System.out.println("PASS native history loading: old turn and page are not shown or copied");
            var search = (org.eclipse.swt.widgets.Text) field(dialog, "search").get(dialog);
            var hits = (org.eclipse.swt.widgets.Table) field(dialog, "hitTable").get(dialog);
            search.setText("~~~java");
            search.notifyListeners(SWT.DefaultSelection, new Event());
            await(display, () -> hits.getItemCount() == 1, "search Markdown source");
            hits.setSelection(0);
            hits.notifyListeners(SWT.Selection, new Event());
            await(display, () -> original.getSelection() && stack.topControl == source
                    && "~~~java".equals(source.getSelectionText()), "precise original match");
            check(((HistoryConversation.Page) current.get(body)).items() == null,
                    "opening a search hit must not render Markdown");
            original.setSelection(false);
            original.notifyListeners(SWT.Selection, new Event());
            await(display, () -> stack.topControl == host && transcript.getText().contains("東京"),
                    "can switch back to rendered history");
            hits.notifyListeners(SWT.Selection, new Event());
            await(display, () -> original.getSelection() && stack.topControl == source,
                    "search hit before fast page change");
            original.setSelection(false);
            original.notifyListeners(SWT.Selection, new Event());
            turns.setSelection(2);
            turns.notifyListeners(SWT.Selection, new Event());
            await(display, () -> transcript.getText().contains("履歴-0!") && transcript.getText().contains("履歴-69!")
                    && !transcript.getText().contains("東京"), "late preparation never replaces a newer page");
            if ("web".equals(expected)) {
                await(display, () -> "web".equals(host.getData(MODE)), "multi-window archive");
                Browser browser = (Browser) ((StackLayout) host.getLayout()).topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log article.assistant .prose')?.textContent === '履歴-0!';
                        """)), "history starts at first item, not at live tail");
                drainAcknowledgment(display);
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const next = document.querySelector('#log article.history button');
                        if (!next) return false;
                        next.click();
                        return true;
                        """)), "history has a next window");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log article.assistant .prose')?.textContent === '履歴-32!';
                        """)), "no skipped history rows");
                jump.select(45);
                jump.notifyListeners(SWT.Selection, new Event());
                await(display, () -> "web".equals(host.getData(MODE)) && Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log article.assistant .prose')?.textContent === '履歴-45!';
                        """)), "selected history item starts the window");
                checkSourceSwitch(display, expected, source, original, stack, host, transcript);
            } else {
                checkSourceSwitch(display, expected, source, original, stack, host, transcript);
            }
            System.out.println("PASS native thread history: deferred Markdown, turn selection, search and source, paged rows");
        } finally {
            dialog.close();
            parent.dispose();
        }
        checkHistorySearchPageSelection(display);
    }

    // Runs before the event loop can deliver the new disk page.
    private static void checkHistoryLoading(Display display, HistoryConversation body, StyledText source,
            Button original, String previousText) {
        check(!source.getText().contains(previousText) && ((StackLayout) body.getLayout()).topControl == source,
                "previous history is still visible under the new selection");
        String loading = UiMessages.text("history.pageLoading");
        check(loading.equals(source.getText()) && source.getSelectionCount() == 0 && !original.getEnabled(),
                "loading message owns the details pane");
        var clipboard = new org.eclipse.swt.dnd.Clipboard(display);
        try {
            source.selectAll();
            source.copy();
            check(loading.equals(clipboard.getContents(org.eclipse.swt.dnd.TextTransfer.getInstance())),
                    "copy while loading cannot copy the old history");
        } finally {
            source.setSelection(0);
            clipboard.dispose();
        }
    }

    private static void checkOptionalFontNotInstalled(Display display) {
        check(!WebTranscriptFonts.available(), "the optional font bundle is not installed");
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        try {
            store.setValue(FONT, true); // a saved preference from the previous bundled UI
            Shell page = new Shell(display);
            try {
                var preference = new WebTranscriptPreference(page, store, () -> { });
                Button font = Arrays.stream(page.getChildren()).filter(Button.class::isInstance)
                        .map(Button.class::cast)
                        .filter(b -> b.getText().equals(UiMessages.text("preference.web.bundledFont")))
                        .findFirst().orElseThrow();
                check(!font.getEnabled() && !font.getSelection() && preference.usesSystemFont(),
                        "preferences report the effective Eclipse font");
                check(Arrays.stream(page.getChildren()).filter(org.eclipse.swt.widgets.Label.class::isInstance)
                        .map(org.eclipse.swt.widgets.Label.class::cast)
                        .anyMatch(label -> label.getText().equals(UiMessages.text("preference.web.bundledFont.missing"))),
                        "preferences tell the user how to add the font");
                preference.save();
                check(store.getBoolean(FONT), "saving unrelated preferences preserves the optional font choice");
            } finally {
                page.dispose();
            }

            Shell host = new Shell(display);
            try {
                StackLayout stack = new StackLayout();
                host.setLayout(stack);
                host.setSize(660, 450);
                StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP);
                stack.topControl = text;
                var data = display.getSystemFont().getFontData()[0];
                data.setHeight(17);
                store.setValue(PreferenceConstants.CHAT_FONT, data.toString());
                store.setValue(PreferenceConstants.CHAT_FONT_SIZE, 17);
                try (var renderer = new ChatTranscriptRenderer(text, null, null);
                     var control = WebTranscriptControl.install(host, text, renderer)) {
                    renderer.applyFont(WebTranscriptPreference.conversationFont(store));
                    host.open();
                    renderer.appendUser("Eclipse conversation font");
                    await(display, () -> "web".equals(host.getData(MODE)), "WebView renders without the optional bundle");
                    Browser browser = (Browser) stack.topControl;
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            const node = document.querySelector('#log .prose');
                            return node && node.textContent.includes('Eclipse conversation font')
                                && Math.abs(parseFloat(getComputedStyle(node).fontSize) - 17 * 96 / 72) < 0.1
                                && !getComputedStyle(node).fontFamily.includes('Codex Transcript Mono')
                                && Array.from(document.fonts).every(face => face.family !== 'Codex Transcript Mono');
                            """)), "WebView applies the Eclipse conversation font and size instead of the missing font");
                    check(Boolean.TRUE.equals(browser.evaluate("""
                            const first = getComputedStyle(document.querySelector('#log .prose')).fontFamily
                                .split(',')[0].trim().replace(/^["']|["']$/g, '');
                            return first === JSON.parse(document.documentElement.style.getPropertyValue('--font'));
                            """)), "the browser uses the font selected through Eclipse");
                }
            } finally {
                host.dispose();
            }
        } finally {
            store.setToDefault(FONT);
            store.setToDefault(PreferenceConstants.CHAT_FONT);
            store.setToDefault(PreferenceConstants.CHAT_FONT_SIZE);
        }
    }

    private static void checkFontPreference(Display display) {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        Shell page = new Shell(display);
        try {
            var preference = new WebTranscriptPreference(page, store, () -> { });
            Button font = Arrays.stream(page.getChildren()).filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> b.getText().equals(UiMessages.text("preference.web.bundledFont")))
                    .findFirst().orElseThrow();
            check(font.getEnabled() && font.getSelection(), "bundled font enabled with WebView");
            font.setSelection(false);
            font.notifyListeners(SWT.Selection, new Event());
            check(store.getBoolean(FONT) && !preference.pending(), "font-only change is staged without a probe");
            check(preference.save() && !store.getBoolean(FONT) && preference.save() && store.getBoolean(PREF),
                    "font-only Apply then OK stays display-only");
            preference.defaults();
            check(font.getSelection() && !store.getBoolean(FONT) && preference.save() && store.getBoolean(FONT),
                    "Restore Defaults stages and saves bundled font");
        } finally {
            page.dispose();
            store.setToDefault(FONT);
        }
    }

    private static void toggle(Button button, boolean checked) {
        button.setSelection(checked);
        button.notifyListeners(SWT.Selection, new Event());
    }

    /** Real preference widgets, with a synthetic model refresh and no network or account. */
    @SuppressWarnings("unchecked")
    private static void checkPreferenceDependencies(Display display) throws Exception {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        var selected = display.getSystemFont().getFontData()[0];
        selected.setHeight(17);
        store.setValue(PreferenceConstants.CHAT_FONT, selected.toString());
        Shell shell = new Shell(display);
        CodexPreferencePage page = new CodexPreferencePage();
        try {
            page.createControl(shell);
            await(display, page::isValid, "preference validation");
            var web = field(page, "webPreference").get(page);
            var bundled = (Button) field(web, "bundledFont").get(web);
            var legacy = (Button) field(web, "legacySwt").get(web);
            var controls = (Composite) field(page, "fontControls").get(page);
            var size = (Combo) field(page, "chatFontSize").get(page);
            var language = (Combo) field(page, "uiLanguage").get(page);
            check(!legacy.getSelection() && bundled.getSelection() && size.getEnabled()
                    && size.getText().equals("17 pt") && Arrays.stream(controls.getChildren()).noneMatch(Control::getEnabled),
                    "bundled blocks only the system font controls and inherits the legacy size");
            toggle(bundled, false);
            check(Arrays.stream(controls.getChildren()).allMatch(Control::getEnabled), "enable font name, choose and reset");
            size.select(size.indexOf("19 pt"));
            toggle(bundled, true);
            language.select(UiLanguage.JAPANESE.selectionIndex());
            language.notifyListeners(SWT.Selection, new Event());
            check(size.getText().equals("19 pt") && bundled.getText().equals("WebView の会話に UDEV Gothic NF を使う")
                    && legacy.getText().contains("SWT") && !controls.getEnabled(),
                    "language preview preserves the selected size and disabled state");

            Button context = (Button) field(page, "contextModeEnabled").get(page);
            var children = (List<Control>) field(page, "contextModeControls").get(page);
            check(children.size() == 6 && children.stream().noneMatch(Control::getEnabled), "context actions start disabled");
            toggle(context, true);
            check(children.stream().allMatch(Control::getEnabled), "context actions enabled together");
            var command = (org.eclipse.swt.widgets.Text) field(page, "contextModeCommand").get(page);
            command.setText("local-test");
            toggle(context, false);
            check(children.stream().noneMatch(Control::getEnabled) && command.getText().equals("local-test"),
                    "disabling context mode preserves its draft");
            var actions = (List<Button>) field(page, "accountButtons").get(page);
            var busy = CodexPreferencePage.class.getDeclaredMethod("setConnectionBusy", boolean.class, String.class);
            busy.setAccessible(true);
            busy.invoke(page, true, "");
            check(actions.size() == 4 && actions.stream().noneMatch(Control::getEnabled), "account actions guarded together");
            busy.invoke(page, false, "");
            check(actions.stream().allMatch(Control::getEnabled), "account actions restored");
            var model = (Combo) field(page, "defaultModel").get(page);
            var effort = (Combo) field(page, "defaultEffort").get(page);
            model.setText("");
            effort.add("draft-effort");
            effort.select(effort.getItemCount() - 1);
            var type = Class.forName(CodexPreferencePage.class.getName() + "$ConnectionSnapshot");
            var ctor = type.getDeclaredConstructors()[0];
            ctor.setAccessible(true);
            var refresh = CodexPreferencePage.class.getDeclaredMethod("applyConnectionSnapshot", type);
            refresh.setAccessible(true);
            var candidate = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelInfo(
                    "candidate", "", "", false, "", List.of(), Map.of());
            var models = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelListResult(List.of(candidate), null);
            refresh.invoke(page, ctor.newInstance(null, models));
            check(model.getText().isEmpty() && effort.getText().equals("draft-effort"), "refresh preserves pending choices");

            page.performDefaults();
            check(bundled.getSelection() && !controls.getEnabled() && size.getSelectionIndex() == 0,
                    "defaults immediately restore dependencies");
            toggle(legacy, true);
            check(!bundled.getSelection() && !bundled.getEnabled() && controls.getEnabled() && size.getEnabled(),
                    "SWT does not claim a bundled font");
            page.performCancel();
            check(store.getBoolean(FONT) && store.getBoolean(PREF)
                    && store.getString(PreferenceConstants.CHAT_FONT).equals(selected.toString())
                    && store.getInt(PreferenceConstants.CHAT_FONT_SIZE) == -1, "cancel leaves original values");
        } finally {
            page.dispose();
            shell.dispose();
            store.setToDefault(PreferenceConstants.CHAT_FONT);
        }
        System.out.println("PASS native preference dependencies: font, legacy SWT, defaults, cancel, context, account, drafts");
    }

    /** The actual page and service, but only a local waiting request (no server/account). */
    private static void checkDisplayPreferencesKeepApproval(Display display) throws Exception {
        var plugin = CodexPlugin.requireDefault();
        var preferences = plugin.getPreferenceStore();
        var service = plugin.service();
        @SuppressWarnings("unchecked")
        var pending = (Set<CompletableFuture<Object>>) field(service, "pendingServerRequests").get(service);
        var approval = new CompletableFuture<Object>();
        Shell shell = new Shell(display);
        CodexPreferencePage page = new CodexPreferencePage();
        try {
            page.createControl(shell);
            await(display, page::isValid, "preference validation");
            // Normalize fresh-workspace defaults before this independent test.
            check(page.performOk(), "initial preference snapshot");
            long active = field(service, "lifecycleGeneration").getLong(service);
            pending.add(approval);
            var font = display.getSystemFont().getFontData()[0];
            font.setHeight(font.getHeight() + 2);
            field(page, "chatFontData").set(page, font.toString());
            var size = (Combo) field(page, "chatFontSize").get(page);
            size.select(size.indexOf("18 pt"));
            ((Combo) field(page, "uiFontSize").get(page)).select(6);
            ((Combo) field(page, "uiLanguage").get(page)).select(UiLanguage.JAPANESE.selectionIndex());
            check(page.performOk() && preferences.getString(PreferenceConstants.CHAT_FONT).equals(font.toString())
                    && preferences.getInt(PreferenceConstants.CHAT_FONT_SIZE) == 18
                    && ChatTranscriptRenderer.decodeFont(WebTranscriptPreference.conversationFont(preferences)).getHeight() == 18
                    && preferences.getInt(PreferenceConstants.UI_FONT_SIZE) > 0
                    && UiLanguage.JAPANESE.preferenceValue().equals(preferences.getString(PreferenceConstants.UI_LANGUAGE)),
                    "display settings applied");
            check(!approval.isDone() && field(service, "lifecycleGeneration").getLong(service) == active,
                    "saving only display settings must keep a pending approval and the connection");
            check(page.performOk() && !approval.isDone(), "unchanged OK must keep a pending approval");

            Spinner timeout = (Spinner) field(page, "timeout").get(page);
            timeout.setSelection(timeout.getSelection() + 1);
            check(page.performOk() && field(service, "lifecycleGeneration").getLong(service) == active + 1
                    && Map.of("decision", "decline").equals(approval.getNow(null)),
                    "an actual RPC setting change still disconnects");
            System.out.println("PASS native preferences: appearance/no-op keep approval; RPC change reconnects");
        } finally {
            pending.remove(approval);
            page.dispose();
            shell.dispose();
            for (String key : List.of(PreferenceConstants.CHAT_FONT, PreferenceConstants.CHAT_FONT_SIZE,
                    PreferenceConstants.UI_FONT_SIZE,
                    PreferenceConstants.UI_LANGUAGE, PreferenceConstants.REQUEST_TIMEOUT_SECONDS)) {
                preferences.setToDefault(key);
            }
        }
    }

    private static void checkPreference(Display display, String expected, boolean cancel) {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        Shell page = new Shell(display);
        try {
            WebTranscriptPreference preference = new WebTranscriptPreference(page, store, () -> { });
            Button checkbox = Arrays.stream(page.getChildren()).filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> b.getText().equals(UiMessages.text("preference.web.enabled")))
                    .findFirst().orElseThrow();
            Button bundled = Arrays.stream(page.getChildren()).filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> b.getText().equals(UiMessages.text("preference.web.bundledFont")))
                    .findFirst().orElseThrow();
            page.open();
            check(checkbox.getSelection() && !preference.pending(), "legacy SWT does not run a probe");
            check(!bundled.getEnabled() && !bundled.getSelection() && preference.usesSystemFont(),
                    "SWT hides the pending WebView font choice");
            checkbox.setSelection(false);
            checkbox.notifyListeners(SWT.Selection, new Event());
            check(preference.pending() && !preference.save() && !store.getBoolean(PREF),
                    "checking cannot commit ON");
            if (cancel) {
                page.dispose();
                check(!preference.pending() && !preference.save() && !store.getBoolean(PREF),
                        "closing the preference cancels the probe");
                return;
            }
            await(display, () -> !preference.pending(), "probe completion");
            check(!store.getBoolean(PREF), "probe alone must not change the stored value");
            boolean success = "web".equals(expected);
            if (!success) check(preferenceStatus(page).contains("WebKitGTK"),
                    "failed explicit probe explains the runtime prerequisites");
            check(bundled.getEnabled() == success && bundled.getSelection() == success && store.getBoolean(FONT),
                    "a failed probe restores SWT without losing the WebView font");
            check(checkbox.getSelection() != success && preference.save() == success
                    && store.getBoolean(PREF) == success, "only an acknowledged probe permits ON");
        } finally {
            if (!page.isDisposed()) page.dispose();
        }
    }

    private static void checkFindRefocus(Display display, Browser browser, WebTranscriptControl control) {
        drainAcknowledgment(display);
        control.find();
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.activeElement?.id === 'query';
                """)), "find from the native WebView action");
        check(Boolean.TRUE.equals(browser.evaluate("""
                const query = document.querySelector('#query');
                query.value = '大阪';
                query.dispatchEvent(new Event('input'));
                for (let i = 0; i < 17; i++) {
                    query.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', bubbles: true}));
                }
                return document.querySelector('#count').textContent === '18 / 25';
                """)), "move to a later result with Enter");
        drainAcknowledgment(display);
        check(Boolean.TRUE.equals(browser.evaluate("""
                window.searchScroll = scrollY;
                document.querySelector('#next').focus({preventScroll: true});
                return scrollY > 0;
                """)), "remember the active result's scroll position");
        control.find();
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.activeElement?.id === 'query';
                """)), "refocus the open search from the native action");
        check(Boolean.TRUE.equals(browser.evaluate("""
                const query = document.querySelector('#query');
                const count = document.querySelector('#count');
                if (count.textContent !== '18 / 25' || Math.abs(scrollY - window.searchScroll) > 2 ||
                    query.selectionStart !== 0 || query.selectionEnd !== query.value.length) return false;
                for (const modifier of [{ctrlKey: true}, {metaKey: true}]) {
                    query.dispatchEvent(new KeyboardEvent('keydown', {key:'f', bubbles:true, ...modifier}));
                    if (count.textContent !== '18 / 25' || Math.abs(scrollY - window.searchScroll) > 2) return false;
                }
                query.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', bubbles:true}));
                if (count.textContent !== '19 / 25') return false;
                query.dispatchEvent(new KeyboardEvent('keydown', {key:'Escape', bubbles:true}));
                return document.getElementById('find').hidden;
                """)), "refocusing does not move or reset the current result");
        System.out.println("PASS native find shortcut preserves the active match and scroll position");
    }

    private static void exercise(Display display, String expected) {
        Shell host = new Shell(display);
        try {
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(660, 450);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            stack.topControl = text;
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                host.open();
                // Install the missing-asset fixture before the first request, even
                // when the first message is plain text rather than a table.
                if ("reopened".equals(expected)) {
                    CodexPlugin.requireDefault().getPreferenceStore().setValue(FONT, false);
                }
                renderer.appendUser("日本語の表を表示");
                renderer.beginStreaming(Role.ASSISTANT, "Codex");
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "作成中");
                if ("web".equals(expected) || "reopened".equals(expected)) {
                    await(display, () -> "web".equals(host.getData(MODE)), "first web paint");
                    Browser browser = (Browser) stack.topControl;
                    check("webkit".equals(browser.getBrowserType()), "expected WebKitGTK");
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                            "return document.getElementById('log').textContent.includes('作成中');")),
                            "initial streamed text");
                    if ("reopened".equals(expected)) {
                        checkMissingFont(display, renderer, browser);
                        checkBrowserDisposal(display, host, renderer, control, text, browser);
                        return;
                    }
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            const text = document.querySelector('#log .assistant .prose');
                            return text && getComputedStyle(text).fontFamily.includes('Codex Transcript Mono')
                                && Array.from(document.fonts).some(f => f.weight === '400' && f.status === 'loaded');
                            """)), "plain streaming text uses the bundled font without code or tables");
                    long start = System.nanoTime();
                    renderer.finishStreaming(Role.ASSISTANT, "Codex", FINAL);
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            return document.querySelectorAll('#log table').length === 1
                                && document.querySelector('#log td').textContent === '東京'
                                && document.querySelector('#log pre code')?.textContent.trim() === 'int count = 2;'
                                && document.querySelector('#log pre code .keyword')?.textContent === 'int'
                                && !document.getElementById('log').textContent.includes('作成中');
                            """)), "authoritative replacement and semantic table/code");
                    drainAcknowledgment(display);
                    checkFonts(display, browser, control, renderer, start);
                    checkFindRefocus(display, browser, control);
                    // Simulate a stale surface and ask production code to send a
                    // complete snapshot. Reuse markers alone cannot restore this table.
                    check(Boolean.TRUE.equals(browser.evaluate("""
                            document.querySelector('#log table').remove();
                            return document.querySelector('#log table') === null;
                            """)), "fixture dropped the table");
                    drainAcknowledgment(display);
                    control.resync();
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            return document.querySelector('#log td')?.textContent === '東京';
                            """)), "full resynchronization");
                    drainAcknowledgment(display);
                    check(Boolean.TRUE.equals(browser.evaluate("""
                            window.codexTranscript.find();
                            document.getElementById('query').value = '東京';
                            return !document.getElementById('find').hidden;
                            """)), "search previous conversation");
                    renderer.clear();
                    check(stack.topControl == text && "swt".equals(host.getData(MODE))
                            && !browser.getVisible() && !control.handles(browser),
                            "previous WebView hidden before the new conversation is acknowledged");
                    renderer.appendAssistant("新しい会話");
                    await(display, () -> stack.topControl == browser && Boolean.TRUE.equals(browser.evaluate("""
                            return document.getElementById('log').textContent.includes('新しい会話')
                                && !document.querySelector('#log table')
                                && document.getElementById('find').hidden && !document.getElementById('query').value;
                            """)), "conversation reset");
                    System.out.println("PASS native transcript isolation: stale view and query cleared");
                    checkRestoredActivity(display, renderer, text, browser);
                    checkStreamPosition(display, renderer, browser);
                    checkLongAnswer(display, renderer, control, browser);
                    checkSearchWindow(display, renderer, control, browser);
                    // Model a repeated content-limit rejection after the reduced retry.
                    // The next invocation must still be able to start a fresh WebView.
                    control.failed("content-limit");
                    check(!WebTranscriptControl.sessionBlocked() && stack.topControl == text
                            && text.getText().contains("追加された別の行"), "content failure stays local to this view");
                } else {
                    renderer.finishStreaming(Role.ASSISTANT, "Codex", FINAL);
                    if (!"off".equals(expected)) {
                        await(display, WebTranscriptControl::sessionBlocked, "runtime unavailable");
                    } else {
                        check(!WebTranscriptControl.sessionBlocked(), "OFF is not a startup failure");
                    }
                    check(stack.topControl == text && text.getText().contains("東京")
                            && !text.getText().contains("作成中"), "SWT transcript preserved");
                    checkRestoredActivity(display, renderer, text, null);
                    if ("off".equals(expected)) {
                        renderer.clear();
                        renderer.setAutoScrollEnabled(false);
                        // With a normal Unicode answer one emoji crosses each
                        // UTF-16 cut point of the abbreviated SWT transcript.
                        String answer = "前".repeat(2_999) + "🚀" + "中".repeat(1_200) + "🧩" + "後".repeat(4_999);
                        renderer.appendAssistant(answer);
                        check(text.getText().codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff),
                                "abbreviated SWT answer contains no split Unicode character");
                        check(text.getText().contains("前".repeat(2_999))
                                && text.getText().contains("後".repeat(4_999)), "keep both nearby text slices");
                        check(renderer.displayPage(0, 10).rows().stream().anyMatch(row -> answer.equals(row.source())),
                                "the original answer remains available for WebView and copy");
                        System.out.println("PASS native Unicode at both abbreviation boundaries");
                    }
                    check(Arrays.stream(host.getChildren()).noneMatch(Browser.class::isInstance),
                            "no Browser left behind in SWT mode");
                }
            }
        } finally {
            host.dispose();
        }
        if ("web".equals(expected)) checkLongAnswerUnderSearch(display);
    }

    private static void checkSoleCode(Display display) {
        Shell host = new Shell(display);
        Clipboard clipboard = new Clipboard(display);
        try {
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(660, 450);
            StyledText source = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(source, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, source, renderer)) {
                String code = "長い行 🚀 ".repeat(80).strip();
                renderer.appendUser("```\n" + code + "\n```");
                renderer.appendAssistant("Run:\n\n```\nmake\n```");
                host.open();
                await(display, () -> "web".equals(host.getData(MODE)), "sole code fixture paint");
                Browser browser = (Browser) stack.topControl;
                // The first paint can be acknowledged while WebKit's viewport is still 1x1.
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("return innerWidth > 300;")),
                        "sole code viewport size");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const buttons = document.querySelectorAll('article.user .copy-message');
                        const pre = document.querySelector('article.user pre');
                        const inside = () => {
                            const b = buttons[0].getBoundingClientRect(), p = pre.getBoundingClientRect();
                            return b.top >= p.top && b.bottom <= p.bottom && b.left > p.left && b.right <= p.right;
                        };
                        const start = buttons.length === 1 && inside();
                        pre.scrollLeft = pre.scrollWidth;
                        return start && pre.scrollLeft > 0 && inside()
                            && document.querySelectorAll('article.assistant .copy-message').length === 2;
                        """)), "sole code has one button inside its corner; mixed content keeps both");
                browser.execute("document.querySelector('article.user .copy-message').click()");
                await(display, () -> clipboard.getContents(TextTransfer.getInstance()) instanceof String value
                        && code.equals(value.strip()), "sole code on native clipboard");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                        "return document.querySelector('article.user .copy-message').hasAttribute('data-copied');")),
                        "code copy shows success");
                System.out.println("PASS native sole code copy button");
            }
        } finally {
            clipboard.dispose();
            host.dispose();
        }
    }

    private static void checkMessageClipboard(Display display) {
        Shell host = new Shell(display);
        Clipboard clipboard = new Clipboard(display);
        try {
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(660, 450);
            StyledText source = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            var transfer = TextTransfer.getInstance();
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(source, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, source, renderer)) {
                var requested = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<String>>();
                control.bindThreadCopy(renderer::displayEpoch, () -> {
                    var future = new java.util.concurrent.CompletableFuture<String>();
                    requested.set(future);
                    return future;
                });
                String rawQuestion = "**日本語**の質問 🚀";
                String rawAnswer = "## Answer:\n\n**Markdown**";
                String thread = "You:\nEarliest request not in the displayed DOM\n\nCodex:\n" + rawAnswer;
                renderer.appendSystem("Thread", "New thread");
                renderer.appendUser(rawQuestion);
                renderer.appendAssistant(rawAnswer);
                host.open();
                await(display, () -> "web".equals(host.getData(MODE)), "message clipboard fixture paint");
                Browser browser = (Browser) stack.topControl;
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const q = document.querySelector('article.user .copy-message');
                        const a = document.querySelector('article.assistant .copy-message');
                        return q?.title === q?.getAttribute('aria-label') && !!q?.querySelector('svg[aria-hidden=true]')
                            && q.textContent === '' && !!a && !document.querySelector('article.system .copy-message')
                            && document.getElementById('copy-thread').textContent.trim().length > 0;
                        """)), "question/answer icons have accessible names; thread has text, and no notice copy");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const q = document.querySelector('article.user .copy-message');
                        q.focus(); q.click();
                        return document.activeElement === q && !q.hasAttribute('data-copied');
                        """)), "no optimistic check on the pressed button");
                await(display, () -> rawQuestion.equals(clipboard.getContents(transfer)), "raw question on native clipboard");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                        "return document.querySelector('article.user .copy-message').hasAttribute('data-copied');")),
                        "check only after native clipboard write");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                        "return !document.querySelector('article.user .copy-message').hasAttribute('data-copied');")),
                        "copy check is temporary");
                // Click during a queued repaint. Unlike generic actions this
                // copy must not be discarded when a new snapshot is pending.
                renderer.appendSystem("Notice", "render pending");
                browser.execute("document.querySelector('article.assistant .copy-message').click()");
                await(display, () -> rawAnswer.equals(clipboard.getContents(transfer)), "raw Markdown after a queued render");

                browser.execute("document.getElementById('copy-thread').click()");
                await(display, () -> requested.get() != null, "whole-copy request");
                check(Boolean.TRUE.equals(browser.evaluate(
                        "return !document.getElementById('copy-thread').hasAttribute('data-copied');")),
                        "unfinished read does not show a check");
                requested.getAndSet(null).complete(thread);
                await(display, () -> thread.equals(clipboard.getContents(transfer)), "whole clipboard includes undisplayed history");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                        "return document.getElementById('copy-thread').hasAttribute('data-copied');")),
                        "whole copy shows a check");

                browser.execute("document.getElementById('copy-thread').click()");
                await(display, () -> requested.get() != null, "whole copy with a read failure");
                requested.getAndSet(null).completeExceptionally(new IllegalStateException("fixture failure"));
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.getElementById('copy-feedback').hasAttribute('data-failed')
                            && !document.getElementById('copy-thread').hasAttribute('data-copied');
                        """)), "failed copy has no check");
                check(thread.equals(clipboard.getContents(transfer)), "failed copy does not overwrite the clipboard");

                browser.execute("document.getElementById('copy-thread').click()");
                await(display, () -> requested.get() != null, "pending whole copy before switching");
                renderer.clear();
                renderer.appendUser("new thread");
                requested.getAndSet(null).complete("retired thread");
                drainAcknowledgment(display);
                check(thread.equals(clipboard.getContents(transfer)) && Boolean.TRUE.equals(browser.evaluate("""
                        return document.getElementById('log').textContent.includes('new thread')
                            && !document.getElementById('copy-thread').hasAttribute('data-copied');
                        """)), "a retired result cannot change the clipboard or check mark");
                System.out.println("PASS native message icons, raw clipboard, whole-thread clipboard, failure and stale ACK");
            }
        } finally {
            clipboard.dispose();
            host.dispose();
        }
    }

    private static void checkStreamingFocus(Display display) {
        Shell host = new Shell(display);
        try {
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(660, 450);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                host.open();
                renderer.beginStreaming(Role.ASSISTANT, "Codex");
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "フォーカス試験の生成中");
                await(display, () -> "web".equals(host.getData(MODE)), "focus fixture first WebView paint");
                Browser browser = (Browser) stack.topControl;
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const copy = document.querySelector('article.assistant header .copy-message');
                        copy.focus();
                        return document.activeElement === copy;
                        """)), "focus the streaming Copy message action");
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "の追記");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('article.assistant .prose')?.textContent.includes('追記');
                        """)), "paint the next streaming delta");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        return document.activeElement === document.querySelector('article.assistant header .copy-message');
                        """)), "same Copy message action retains keyboard focus on an append");
                control.find();
                await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                        "return document.activeElement.id === 'query';")), "find from the Copy message action");
                renderer.finishStreaming(Role.ASSISTANT, "Codex", "**フォーカス試験の確定文**");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('article.assistant .prose')?.textContent.includes('確定文');
                        """)), "authoritative focus-check paint");
                Object dbg = browser.evaluate("""
                        if (document.activeElement.id !== 'query') return 'noquery:' + document.activeElement.tagName;
                        document.getElementById('close').click();
                        const c = document.querySelector('article.assistant header .copy-message');
                        const r = c ? c.getBoundingClientRect() : null;
                        return JSON.stringify({same: document.activeElement === c, active: document.activeElement.tagName + '.' + document.activeElement.className,
                            rect: r && [r.top, r.bottom, r.left, r.right], w: innerWidth, h: innerHeight, n: document.querySelectorAll('article.assistant').length});
                        """);
                check(String.valueOf(dbg).contains("\"same\":true"), "close find back to the Copy message action after the final paint: " + dbg);
                System.out.println("PASS native streaming keyboard focus and find return");
            }
        } finally {
            host.dispose();
        }
    }

    private static void checkFonts(Display display, Browser browser, WebTranscriptControl control,
            ChatTranscriptRenderer renderer, long start) {
        long rendered = System.nanoTime();
        String applied = """
                const bundled = 'Codex Transcript Mono';
                const faces = Array.from(document.fonts).filter(f => f.family.includes(bundled));
                const uses = selector => getComputedStyle(document.querySelector(selector)).fontFamily.includes(bundled);
                return [400, 700].every(w => faces.some(f => f.weight === String(w) && f.status === 'loaded'))
                    && ['pre code', 'th', 'td', '.prose code', 'body', '.assistant .prose', 'header'].every(uses);
                """;
        await(display, () -> Boolean.TRUE.equals(browser.evaluate(applied)), "regular and bold applied throughout the conversation");
        long loaded = System.nanoTime();
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const height = document.documentElement.scrollHeight;
                return height > innerHeight && height - scrollY - innerHeight < 3;
                """)), "stay at latest after the bundled font changes the layout");
        // A CSS value alone does not establish that WebKit decoded and used the
        // font. Measure both faces at a whole-pixel cell size to avoid rounding.
        check(Boolean.TRUE.equals(browser.evaluate("""
                const ctx = document.createElement('canvas').getContext('2d');
                const family = getComputedStyle(document.querySelector('pre code')).fontFamily;
                return [400, 700].every(weight => {
                    ctx.font = weight + ' 64px ' + family;
                    const width = text => ctx.measureText(text).width;
                    return Math.abs(width('A') - 32) < .1 && Math.abs(width('あ') - 64) < .1
                        && Math.abs(width('─') - 32) < .1 && Math.abs(width('\uE0B0') - 32) < .1;
                });
                """)), "ASCII, Japanese, box drawing and Powerline widths");
        String size = "return getComputedStyle(document.querySelector('pre code')).fontSize;";
        Object initialSize = browser.evaluate(size);
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        // The fixture installs the control directly, without the view listener.
        // Auto-scroll is on and the reader is above the end: a font-only change must not jump.
        check(renderer.isAutoScrollEnabled(), "auto-scroll is on for the font toggle");
        check(Boolean.TRUE.equals(browser.evaluate("""
                const row = document.querySelectorAll('#log tbody tr')[10];
                window.scrollBy(0, row.getBoundingClientRect().top);
                window.upTop = row.getBoundingClientRect().top;
                return !(window.scrollY + innerHeight >= document.documentElement.scrollHeight - 1);
                """)), "scrolled above the end with auto-scroll on");
        store.setValue(FONT, false);
        control.displayChanged();
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const family = getComputedStyle(document.body).fontFamily;
                return !family.includes('Codex Transcript Mono')
                    && ['pre code', 'th', 'td', '.prose code', '.assistant .prose', 'header'].every(sel =>
                      getComputedStyle(document.querySelector(sel)).fontFamily === family);
                """)), "Eclipse font selected");
        check(initialSize.equals(browser.evaluate(size)), "Eclipse code size preserved");
        check(Boolean.TRUE.equals(browser.evaluate(
                "return Math.abs(document.querySelectorAll('#log tbody tr')[10].getBoundingClientRect().top - window.upTop) < 3;")),
                "font-only change keeps the reader in place with auto-scroll on");
        // The reader scrolled up. A subsequent font load must not pull
        // the conversation back to the bottom.
        renderer.setAutoScrollEnabled(false);
        check(Boolean.TRUE.equals(browser.evaluate("window.scrollTo(0, 0); return true;")), "scroll to top");
        // Read in the middle of the table: that row, not the message top, must stay put.
        check(Boolean.TRUE.equals(browser.evaluate("""
                const row = document.querySelectorAll('#log tbody tr')[15];
                window.scrollBy(0, row.getBoundingClientRect().top);
                window.rowTop = row.getBoundingClientRect().top;
                return true;
                """)), "scroll to a table row");
        long again = System.nanoTime();
        store.setToDefault(FONT);
        control.displayChanged();
        await(display, () -> Boolean.TRUE.equals(browser.evaluate(applied)), "font re-enabled in the same browser");
        long reloaded = System.nanoTime();
        check(Boolean.TRUE.equals(browser.evaluate(
                "return Math.abs(document.querySelectorAll('#log tbody tr')[15].getBoundingClientRect().top - window.rowTop) < 3;")),
                "keep the visible table row in place on reload");
        renderer.setAutoScrollEnabled(true);
        System.out.printf("PASS native bundled fonts: table/code DOM + ACK %d ms, both faces %d ms after final text, "
                + "reload %d ms%n", TimeUnit.NANOSECONDS.toMillis(rendered - start),
                TimeUnit.NANOSECONDS.toMillis(loaded - start), TimeUnit.NANOSECONDS.toMillis(reloaded - again));
    }

    private static void checkCopyTallTable(Display display) {
        Shell host = new Shell(display);
        Clipboard clipboard = new Clipboard(display);
        try {
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            host.setSize(660, 450);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                String wide = "日本語".repeat(4_400);
                String header = "|Head A|Head B|\n|---|---|\n";
                host.open();
                renderer.appendAssistant("導".repeat(10_240 - 31) + "\n" + header
                        + "|a |" + wide + "|\n|b|最後|\n");
                await(display, () -> "web".equals(host.getData(MODE)), "table copy fixture paint");
                Browser browser = (Browser) stack.topControl;
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const table = document.querySelector('#log table');
                        if (!table || table.querySelector('th')?.textContent !== 'Head A'
                                || table.querySelector('td')) return false;
                        table.closest('.block').querySelector('.bar button').click();
                        return true;
                        """)), "copy the table while only its headers are displayed");
                // This test runs on a disposable X display with a synthetic table.
                String expected = "Head A\tHead B\na\t" + wide + "\nb\t最後";
                await(display, () -> expected.equals(clipboard.getContents(TextTransfer.getInstance())),
                        "copy the complete table, with the long and following row");
                System.out.println("PASS native wide table copy: all TSV rows");
            }
        } finally {
            clipboard.dispose();
            host.dispose();
        }
    }

    private static void checkBrowserDisposal(Display display, Composite host, ChatTranscriptRenderer renderer,
            WebTranscriptControl control, StyledText text, Browser browser) {
        drainAcknowledgment(display);
        browser.dispose();
        check(!control.handles(text), "commands must not consult disposed WebView focus");
        await(display, () -> "swt".equals(host.getData(MODE)) && text.isVisible(),
                "browser disposal restores SWT without waiting for a new message");
        check(!WebTranscriptControl.sessionBlocked() && text.getText().contains("表示を継続"),
                "browser disposal keeps the conversation and does not disable other views");
        renderer.appendAssistant("SWTで続行");
        check(text.getText().contains("SWTで続行"), "responses continue with the native control");
        System.out.println("PASS native disposal: SWT retains the conversation");
    }

    private static void checkMissingFont(Display display, ChatTranscriptRenderer renderer, Browser browser) {
        // A new browser, with only its optional asset channel unavailable. Keep
        // the real conversation bridge and verify another message still arrives.
        check(Boolean.TRUE.equals(browser.evaluate("""
                const bridge = window.codexTranscriptEvent;
                window.fontUnavailable = false;
                window.codexTranscriptEvent = message => {
                    if (JSON.parse(message).type === 'font') {
                        window.fontUnavailable = true;
                        return null;
                    }
                    return bridge(message);
                };
                return true;
                """)), "missing font fixture");
        CodexPlugin.requireDefault().getPreferenceStore().setToDefault(FONT);
        renderer.finishStreaming(Role.ASSISTANT, "Codex", FINAL);
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("return window.fontUnavailable;")),
                "missing face requested");
        renderer.appendAssistant("表示を継続");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const code = document.querySelector('pre code');
                return !!code && !getComputedStyle(code).fontFamily.includes('Codex Transcript Mono')
                    && document.getElementById('log').textContent.includes('表示を継続');
                """)), "missing face does not prevent further WebView updates");
        System.out.println("PASS native missing font: WebView stays active");
        checkActivityCollapsePosition(display);
    }

    private static void checkSearchWindow(Display display, ChatTranscriptRenderer renderer,
            WebTranscriptControl control, Browser browser) {
        renderer.setAutoScrollEnabled(true);
        renderer.clear();
        renderer.appendAssistant("needle 古い行");
        renderer.appendAssistant("needle 読んでいる行");
        renderer.appendAssistant("needle 次の行");
        for (int i = 0; i < 29; i++) renderer.appendAssistant("検索対象外の行 " + i);
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.querySelectorAll('article.assistant').length === 32;
                """)), "render a full page of search results");
        control.find();
        await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                "return document.activeElement.id === 'query';")), "focus find for rolling page");
        check(Boolean.TRUE.equals(browser.evaluate("""
                const query = document.getElementById('query');
                query.value = 'needle';
                query.dispatchEvent(new Event('input'));
                document.getElementById('next').click();
                return document.getElementById('count').textContent === '2 / 3';
                """)), "select the middle result");
        renderer.appendAssistant("新しく追加された行");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.getElementById('log').textContent.includes('新しく追加された行')
                    && document.getElementById('count').textContent === '1 / 2';
                """)), "retain the same search result after the display window advances");
        renderer.appendAssistant("追加された別の行");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.getElementById('log').textContent.includes('追加された別の行')
                    && document.getElementById('count').textContent === '1 / 1';
                """)), "advance when the selected result leaves the window");
        browser.evaluate("document.getElementById('close').click(); return true;");
        System.out.println("PASS native rolling search results");
    }

    private static void clickDisclosure(Browser browser, int index) {
        check(Boolean.TRUE.equals(browser.evaluate("""
                const card = document.querySelectorAll('#log article.activity')[1];
                const control = card.querySelectorAll('button[aria-expanded]')[%d];
                if (!control) return false;
                control.click();
                return true;
                """.formatted(index))), "activate disclosure " + index);
    }

    private static void checkOperationStates(Display display, Browser browser, boolean command, boolean tool) {
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const card = document.querySelectorAll('#log article.activity')[1];
                const controls = card.querySelectorAll('button[aria-expanded]');
                return controls.length === 3 && controls[0].getAttribute('aria-expanded') === 'true'
                    && controls[1].textContent.includes('$ example')
                    && controls[1].getAttribute('aria-expanded') === '%s'
                    && controls[2].textContent.includes('Tool/recovered')
                    && controls[2].getAttribute('aria-expanded') === '%s';
                """.formatted(command, tool))), "expanded activity: command=" + command + ", tool=" + tool);
        drainAcknowledgment(display);
    }

    private static void checkCollapsedActivity(Display display, Browser browser) {
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const card = document.querySelectorAll('#log article.activity')[1];
                const controls = card.querySelectorAll('button[aria-expanded]');
                return controls.length === 1 && controls[0].getAttribute('aria-expanded') === 'false';
                """)), "closing publishes collapsed state and removes nested controls");
        drainAcknowledgment(display);
    }

    private static void checkRestoredActivity(Display display, ChatTranscriptRenderer renderer,
            StyledText text, Browser browser) {
        checkChangedFiles(display, renderer, text, browser);
        checkSummarizedChangedFiles(display, renderer, text, browser);
        var prompt = Map.of("type", "userMessage", "content", List.of(Map.of("type", "text", "text", "Question")));
        var history = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot("test", "", "", "", "",
                List.of(Map.of("id", "timing", "items", List.of(prompt, Map.of("type", "agentMessage", "text", "A"))),
                        Map.of("id", "recorded", "items", List.of(prompt,
                                Map.of("type", "commandExecution", "command", "example", "aggregatedOutput", "result"),
                                Map.of("type", "agentMessage", "text", "Answer\n\n".repeat(30))))), Map.of());
        // The full CLI order is not necessarily the plugin's first-seen
        // order. Exercise a supplemental row through the actual widget bridge.
        var recorded = new TurnActivityTracker();
        recorded.complete("first", "Command", "$ example\nresult");
        recorded.complete("second", "Tool", "Tool/recovered\nrestored result");
        renderer.renderTurns(jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.turns(history),
                id -> "timing".equals(id) ? 29_000L : 10_000L, Map.of("recorded", recorded.archive()));
        check(renderer.isAutoScrollEnabled(), "exercise activity with following enabled");
        if (browser == null) {
            String label = UiMessages.text("view.thinking.showDetails");
            int at = text.getText().indexOf(label);
            check(at > text.getText().indexOf("10s") && at == text.getText().lastIndexOf(label),
                    "only the recorded turn has a details control");
            text.setSelection(at);
            Event key = new Event();
            key.keyCode = SWT.CR;
            text.notifyListeners(SWT.KeyDown, key);
            check(text.getText().contains("$ example") && text.getText().contains("Tool/recovered"),
                    "SWT Enter reveals both restored operations");
        } else {
            await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                    const cards = document.querySelectorAll('#log article.activity');
                    return cards.length === 2 && cards[0].textContent.includes('29s')
                        && !cards[0].querySelector('button')
                        && cards[1].querySelector('button')?.getAttribute('aria-expanded') === 'false';
                    """)), "time-only card is inert");
            drainAcknowledgment(display);
            check(Boolean.TRUE.equals(browser.evaluate("""
                    const card = document.querySelectorAll('#log article.activity')[1];
                    card.scrollIntoView({block:'start'});
                    if (scrollY + innerHeight >= document.documentElement.scrollHeight - 50) return false;
                    window.activityTop = card.getBoundingClientRect().top;
                    card.querySelector('button').click();
                    return true;
                    """)), "open restored details above the end");
            await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                    const card = document.querySelectorAll('#log article.activity')[1];
                    return card.querySelector('.prose').textContent.includes('$ example')
                        && card.querySelector('.prose').textContent.includes('Tool/recovered')
                        && Math.abs(card.getBoundingClientRect().top - window.activityTop) < 2;
                    """)), "WebView expands details in place without following the tail");
            drainAcknowledgment(display);
        }
        // The changed-files index can complete after the user opened a disclosure.
        // The follow setting must not treat these historical records as fresh output.
        var late = new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("late.txt", "add");
        renderer.setTurnChangesProvider((id, files) -> !"recorded".equals(id) ? files
                : new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                        jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, List.of(late)), null);
        renderer.refreshFileChangesForVisibleTurns();
        renderer.setTurnChangesProvider(null, null);
        check(text.getText().contains("late.txt") && text.getText().contains("$ example"),
                "SWT preserves expanded operations during file backfill");
        if (browser != null) {
            await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                    const card = document.querySelectorAll('#log article.activity')[1];
                    return !!document.querySelector('#log article.changes')
                        && card.querySelector('.prose').textContent.includes('$ example')
                        && Math.abs(card.getBoundingClientRect().top - window.activityTop) < 2;
                    """)), "late file records keep the expanded WebView card in place");
            drainAcknowledgment(display);
            NativeOperationSearchStatusAcceptance.verify(display, renderer, browser);
            // The restored archive contributes a second, independent operation.
            checkOperationStates(display, browser, false, false);
            clickDisclosure(browser, 1);
            checkOperationStates(display, browser, true, false);
            clickDisclosure(browser, 2);
            checkOperationStates(display, browser, true, true);
            clickDisclosure(browser, 1);
            checkOperationStates(display, browser, false, true);
            clickDisclosure(browser, 0);
            checkCollapsedActivity(display, browser);
            clickDisclosure(browser, 0);
            checkOperationStates(display, browser, false, false);
            clickDisclosure(browser, 0);
            checkCollapsedActivity(display, browser);
            System.out.println("PASS native activity disclosure accessibility states");
        }
        String compact = ChatTranscriptRenderer.compactToBudget("A".repeat(3_000) + "_END", 500);
        check(compact.length() <= 500 && compact.endsWith("_END"),
                "a localized multi-digit omission count must not cut off the command result");
        System.out.println("PASS native restored activity: " + (browser == null ? "SWT" : "WebView"));
    }

    private static void checkStreamPosition(Display display, ChatTranscriptRenderer renderer, Browser browser) {
        renderer.clear();
        renderer.setAutoScrollEnabled(true);
        renderer.beginStreaming(Role.ASSISTANT, "Codex");
        renderer.appendStreaming(Role.ASSISTANT, "Codex", "読みかけの行\n".repeat(120));
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.querySelector('#log article.assistant .prose')?.textContent.includes('読みかけの行')
                    && document.documentElement.scrollHeight > innerHeight + 400;
                """)), "long live answer");
        drainAcknowledgment(display);
        renderer.setAutoScrollEnabled(false);
        check(Boolean.TRUE.equals(browser.evaluate("""
                window.scrollTo(0, 175);
                window.readingY = window.scrollY;
                return window.readingY > 0 && document.querySelector('#log .prose').getBoundingClientRect().top < 0;
                """)), "reading within the streamed message");
        renderer.appendStreaming(Role.ASSISTANT, "Codex", "追加された行");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                return document.querySelector('#log .prose').textContent.includes('追加された行');
                """)), "streaming append after disabling follow");
        check(Boolean.TRUE.equals(browser.evaluate("return Math.abs(window.scrollY - window.readingY) < 2;")),
                "streaming append must not move the reader");
        renderer.finishStreaming();
        renderer.setAutoScrollEnabled(true);
        System.out.println("PASS native streaming reading position");
    }

    private static void checkLongAnswer(Display display, ChatTranscriptRenderer renderer,
            WebTranscriptControl control, Browser browser) {
        renderer.clear();
        renderer.appendAssistant("先頭" + "あ".repeat(12_345) + "末尾");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const part = document.querySelector('#log article.assistant .prose')?.textContent;
                return !!part && part.startsWith('先頭') && !part.endsWith('末尾');
                """)), "first part of a long answer");
        drainAcknowledgment(display);
        dropNextPaint(browser);
        clickPart(browser, "laterPart");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const article = document.querySelector('#log article.assistant');
                const part = article?.querySelector('.prose')?.textContent;
                return window.fixturePaintDropped && !!part && part.endsWith('末尾') && !part.startsWith('先頭')
                    && document.activeElement === article;
                """)), "replay focuses the last part of a long answer");
        clickPart(browser, "earlierPart");
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const part = document.querySelector('#log article.assistant .prose')?.textContent;
                return !!part && part.startsWith('先頭') && !part.endsWith('末尾');
                """)), "previous part of a long answer");
        drainAcknowledgment(display);
        renderer.setAutoScrollEnabled(false);
        dropNextPaint(browser);
        control.latest();
        control.shrink();
        await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                const part = document.querySelector('#log article.assistant .prose')?.textContent;
                return window.fixturePaintDropped && !!part && part.startsWith('先頭') && part.length <= 2560
                    && document.documentElement.scrollHeight > innerHeight
                    && document.documentElement.scrollHeight - innerHeight - window.scrollY <= 1;
                """)), "replay honors explicit latest with automatic scroll off");
        System.out.println("PASS native long-answer navigation and reduced replay");
        System.out.println("PASS native timeout retry: focus and explicit latest preserved");
    }

    /** Drop one otherwise valid frame before it changes the visible document. */
    private static void dropNextPaint(Browser browser) {
        check(Boolean.TRUE.equals(browser.evaluate("""
                const bridge = window.codexTranscriptEvent;
                window.fixturePaintDropped = false;
                document.getElementById('log').focus({preventScroll: true});
                window.scrollTo(0, 0);
                window.codexTranscriptEvent = message => {
                    if (JSON.parse(message).type === 'pull') {
                        window.codexTranscriptEvent = bridge;
                        window.fixturePaintDropped = true;
                        return null;
                    }
                    return bridge(message);
                };
                return true;
                """)), "transient missed paint fixture");
    }

    private static void checkQuotedContinuation(Display display) {
        Shell shell = new Shell(display);
        try {
            StackLayout stack = new StackLayout();
            shell.setLayout(stack);
            shell.setSize(540, 400);
            StyledText text = new StyledText(shell, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            stack.topControl = text;
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(shell, text, renderer)) {
                shell.open();
                String quote = ("> " + "Notes on scope and prior releases. ".repeat(400)).substring(0, 10_240);
                renderer.appendAssistant(quote + "| Label | State |\r\n| --- | --- |\r\n| EAST | Ready |\r\n\r\n"
                        + "| Real key | Real value |\r\n| --- | --- |\r\n| West | complete |\r\n");
                await(display, () -> "web".equals(shell.getData(MODE)), "WebView for quoted continuation");
                Browser browser = (Browser) stack.topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log article.assistant .prose')?.textContent.startsWith('> ');
                        """)), "first page of the quote");
                drainAcknowledgment(display);
                clickPart(browser, "laterPart");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return [...document.querySelectorAll('#log th')].some(h => h.textContent === 'Real key');
                        """)), "the genuine table is visible on the continuation");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const text = document.querySelector('#log .prose')?.textContent;
                        const tables = document.querySelectorAll('#log table');
                        return text?.startsWith('| Label | State |') && text.includes('| EAST | Ready |')
                            && tables.length === 1 && tables[0].querySelector('th').textContent === 'Real key'
                            && document.querySelectorAll('#log .bar button').length === 1;
                        """)), "continued quote stays text and does not add a spurious table or copy button");
                System.out.println("PASS native Markdown continuation keeps literal quote text");
            }
        } finally {
            shell.dispose();
        }
    }

    private static void checkFramedChangedFiles(Display display, String expected) throws Exception {
        String[] paths = {"src/main/login/messages.properties", "src/main/admin/messages.properties", "app/resources/messages_ja.properties",
                "app/resources/config.properties", "tests/WindowTest.java", "docs/configuration.md",
                "docs/obsolete.md", "README.md"};
        String[] kinds = {"add", "update", "update", "update", "add", "add", "delete", "update"};
        var changes = new java.util.ArrayList<jp.updateit.editroom.mcchappy.core.FileChangeRecord.File>();
        for (int i = 0; i < paths.length; i++) {
            changes.add(new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File(paths[i], kinds[i]));
        }
        String list = changes.stream().map(file -> file.marker() + " " + file.path())
                .collect(java.util.stream.Collectors.joining("\n"));
        String answer = "**UpdatedFiles:**\n\n~~~text\n" + list + "\n~~~\n\nVerification: OK";
        var clipboard = new Clipboard(display);
        var shell = new Shell(display);
        try {
            shell.setText("MC-Chappy — Changed Files");
            shell.setSize(760, 500);
            var stack = new StackLayout();
            shell.setLayout(stack);
            var text = new StyledText(shell, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            text.setBackground(display.getSystemColor(SWT.COLOR_WHITE));
            stack.topControl = text;
            try (var renderer = new ChatTranscriptRenderer(text, null, null);
                 var controller = WebTranscriptControl.install(shell, text, renderer)) {
                var cwd = java.nio.file.Path.of("/fixture").toAbsolutePath();
                renderer.setChangedFileActions((turn, files) -> files.files().stream().map(file ->
                        new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path(), file.path(),
                                () -> { }, () -> { }, cwd.resolve(file.path()), cwd, new ChangedFilesList.ProjectPath(
                                        "Example", file.path()))).toList(), () -> { });
                shell.open();
                renderer.appendAssistant(answer);
                renderer.appendFileChanges("fixture", new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                        jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, changes));
                String mode = "web".equals(expected) ? "web" : "swt";
                await(display, () -> stack.topControl != null && mode.equals(shell.getData(MODE)), "file frame runtime");
                String copy = "[" + UiMessages.text("view.web.copyCode") + "]";
                String shown = text.getText();
                String first = "Example / src/main/login/messages.properties";
                check(shown.indexOf(copy) > shown.indexOf("text") && shown.indexOf(copy) < shown.indexOf(first)
                        && shown.contains("Example / src/main/admin/messages.properties") && shown.contains("Example / messages_ja.properties")
                        && !shown.contains(paths[2]) && !shown.contains(paths[3])
                        && !shown.contains(UiMessages.text("view.changes.historyTitle", paths.length))
                        && answer.equals(renderer.messageTextAt(shown.indexOf(first))),
                        "SWT shortens deep paths and disambiguates duplicate file names without changing Markdown");
                if (stack.topControl instanceof Browser browser) {
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            const box = document.querySelector('#log .change-file-block');
                            const rows = [...(box?.querySelectorAll('.change-file-row') || [])];
                            return !!box?.querySelector('pre code') && rows.length === 8
                                && rows[0].querySelector('.change-file-status').textContent.trim() === 'A'
                                && rows[6].querySelector('.change-file-status').textContent.trim() === 'D'
                                && rows.every(r => r.querySelector('.change-file-path').tabIndex === 0)
                                && rows[0].querySelector('.change-file-path').textContent === 'Example / src/main/login/messages.properties'
                                && rows[1].querySelector('.change-file-path').textContent === 'Example / src/main/admin/messages.properties'
                                && rows[2].querySelector('.change-file-path').textContent === 'Example / messages_ja.properties'
                                && !box.textContent.includes('app/resources/')
                                && rows.every((r, i) => i === 0 || r.getBoundingClientRect().top > rows[i-1].getBoundingClientRect().top)
                                && !document.querySelector('#log article.changes')
                                && !document.querySelector('#log .block:not(.change-file-block) pre');
                            """)), "eight tracked rows in the original text code frame");
                    drainAcknowledgment(display);
                    if (System.getenv("CODEX_FILE_FRAME_SCREENSHOTS") != null) {
                        browser.execute("""
                                window.scrollTo(0, 0);
                                requestAnimationFrame(() => requestAnimationFrame(() => { window.fileFramePainted = true; }));
                                """);
                        await(display, () -> Boolean.TRUE.equals(browser.evaluate("return window.fileFramePainted === true;")),
                                "file frame reached the GTK compositing frame");
                        frameCapture(display, shell, stack, expected);
                    }
                    browser.execute("document.querySelector('#log .copy-file-list').click();");
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                            "return document.querySelector('#log .copy-file-list').hasAttribute('data-copied');")),
                            "file code copy receives Java ACK");
                } else {
                    frameCapture(display, shell, stack, expected);
                    activateChangedFile(text, shown.indexOf(copy));
                }
                check(list.equals(clipboard.getContents(org.eclipse.swt.dnd.TextTransfer.getInstance())),
                        "code copy includes only status and file paths");
                for (var setting : PreferenceConstants.ChangedFilePath.values()) {
                    renderer.setChangedFilePath(setting.name());
                    String expectedPath = switch (setting) {
                        case DUPLICATES -> "Example / messages_ja.properties";
                        case PROJECT_RELATIVE -> "Example / " + paths[2];
                        case ABSOLUTE -> cwd.resolve(paths[2]).toString();
                    };
                    int offset = text.getText().indexOf(expectedPath);
                    check(offset >= 0 && answer.equals(renderer.messageTextAt(offset)),
                            "SWT relabels without changing message copy: " + setting);
                    if (stack.topControl instanceof Browser browser) {
                        await(display, () -> expectedPath.equals(browser.evaluate(
                                "return document.querySelectorAll('#log .change-file-path')[2]?.textContent;")),
                                "WebView redraws the same frame: " + setting);
                        drainAcknowledgment(display);
                    }
                }
                clipboard.clearContents();
                if (stack.topControl instanceof Browser browser) {
                    browser.execute("document.querySelector('#log .copy-file-list').click();");
                    await(display, () -> list.equals(clipboard.getContents(org.eclipse.swt.dnd.TextTransfer.getInstance())),
                            "absolute mode copies the original file list through Java");
                } else {
                    activateChangedFile(text, text.getText().indexOf(copy));
                }
                check(list.equals(clipboard.getContents(org.eclipse.swt.dnd.TextTransfer.getInstance())),
                        "absolute display paths do not leak into file-list copy");
            }
            System.out.println("PASS native screenshot-style text frame and file-only copy: " + expected);
        } finally {
            shell.dispose();
            clipboard.dispose();
        }
    }

    private static void frameCapture(Display display, Shell shell, StackLayout stack, String expected) {
        String output = System.getenv("CODEX_FILE_FRAME_SCREENSHOTS");
        if (output == null || "web".equals(expected) && !(stack.topControl instanceof Browser)) return;
        var size = shell.getClientArea();
        var corner = shell.toDisplay(0, 0);
        // GC reads the X drawable, so permit GTK's compositor to present
        // after WebView has finished its DOM and animation-frame checks.
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        display.timerExec(160, () -> ready.set(true));
        await(display, ready::get, "screenshot drawable presented");
        display.update();
        var image = new org.eclipse.swt.graphics.Image(display, size.width, size.height);
        var gc = new org.eclipse.swt.graphics.GC(display);
        try {
            gc.copyArea(image, corner.x, corner.y);
            var loader = new org.eclipse.swt.graphics.ImageLoader();
            loader.data = new org.eclipse.swt.graphics.ImageData[] {image.getImageData()};
            loader.save(java.nio.file.Path.of(output, "Changed-Files-" + expected + ".png").toString(), SWT.IMAGE_PNG);
        } finally {
            gc.dispose();
            image.dispose();
        }
    }

    private static void checkChangedFiles(Display display, ChatTranscriptRenderer renderer,
            StyledText text, Browser browser) {
        String answer = "Done\n\n## Changed Files\n- `src/Result.java`\n\nVerification: OK";
        String[] compared = {""};
        var cwd = java.nio.file.Path.of("/project");
        renderer.setChangedFileActions((turn, files) -> files.files().stream().map(file ->
                new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path(), file.path(),
                        () -> compared[0] = turn + ":" + file.path(), () -> { }, cwd.resolve(file.path()), cwd))
                .toList(), null);
        var prompt = Map.of("type", "userMessage", "content", List.of(Map.of("type", "text", "text", "Edit")));
        var edit = Map.of("type", "fileChange", "id", "edit", "status", "completed",
                "changes", List.of(Map.of("path", "src/Result.java", "kind", "update")));
        var history = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot("test", "", "", "", "",
                List.of(Map.of("id", "saved", "items", List.of(prompt, edit,
                        Map.of("type", "agentMessage", "text", answer)))), Map.of());
        for (String turn : List.of("saved", "live")) {
            if (turn.equals("saved")) {
                renderer.renderTurns(jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.turns(history), id -> -1L);
            } else {
                renderer.clear();
                renderer.appendUser("Edit live");
                renderer.appendStreaming(Role.ASSISTANT, "Codex", answer);
                renderer.finishStreaming();
                renderer.appendFileChanges(turn, new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                        jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                        List.of(new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("src/Result.java", "update"))));
            }
            String body = text.getText();
            String diff = "[" + UiMessages.text("view.changes.diff") + "]";
            int at = body.indexOf(diff);
            check(body.indexOf("Result.java") >= 0 && body.indexOf("Result.java") == body.lastIndexOf("Result.java")
                    && at > body.indexOf("Result.java") && at < body.indexOf("Verification: OK"),
                    "SWT keeps the answer list and places its diff beside the file");
            if (browser == null) {
                text.setSelection(at);
                Event enter = new Event();
                enter.keyCode = SWT.CR;
                text.notifyListeners(SWT.KeyDown, enter);
            } else {
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const row = document.querySelector('#log article.assistant .change-file-block pre');
                        return document.querySelector('#log article.user .prose')?.textContent === '%s'
                            && !!row && row.querySelectorAll('button').length === 2
                            && row.textContent.split('Result.java').length === 2
                            && !document.querySelector('#log article.changes');
                        """.formatted(turn.equals("saved") ? "Edit" : "Edit live"))),
                        "one WebView list with compare and reveal actions");
                drainAcknowledgment(display);
                browser.execute("document.querySelector('#log article.assistant .inline-file-action').click();");
            }
            await(display, () -> compared[0].equals(turn + ":src/Result.java"), "compare the original turn");
        }
        renderer.setChangedFileActions(null, null);
        System.out.println("PASS native unified Changed Files, history and live: " + (browser == null ? "SWT" : "WebView"));
    }

    private static void checkSummarizedChangedFiles(Display display, ChatTranscriptRenderer renderer,
            StyledText text, Browser browser) {
        String answer = "Summary: history-test-1.txt〜history-test-20.txtを追加\n\n"
                + "**Changed Files:**\n- A — 上記20ファイル（プロジェクト直下）\n\nVerification:\n- OK\n\nRisks:\nNone";
        String[] invoked = {""};
        var cwd = java.nio.file.Path.of("/project");
        renderer.setChangedFileActions((turn, files) -> files.files().stream().map(file ->
                new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path(), file.path(),
                        () -> invoked[0] = "diff:" + turn + ":" + file.path(),
                        () -> invoked[0] = "reveal:" + turn + ":" + file.path(), cwd.resolve(file.path()), cwd))
                .toList(), null);
        var paths = java.util.stream.IntStream.rangeClosed(1, 20)
                .mapToObj(i -> "history-test-" + i + ".txt").toList();
        var changes = paths.stream().map(path -> Map.of("path", path, "kind", "add")).toList();
        var history = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot("test", "", "", "", "",
                List.of(Map.of("id", "saved", "items", List.of(
                        Map.of("type", "userMessage", "content", List.of(Map.of("type", "text", "text", "Add saved"))),
                        Map.of("type", "fileChange", "id", "edit", "status", "completed", "changes", changes),
                        Map.of("type", "agentMessage", "text", answer)))), Map.of());
        var shell = text.getShell();
        var original = shell.getSize();
        shell.setSize(330, original.y);
        try {
            for (String turn : List.of("saved", "live")) {
                if (turn.equals("saved")) {
                    renderer.renderTurns(jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.turns(history), id -> -1L);
                } else {
                    renderer.clear();
                    renderer.appendUser("Add live");
                    renderer.appendStreaming(Role.ASSISTANT, "Codex", answer);
                    renderer.finishStreaming();
                    renderer.appendFileChanges(turn, new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                            jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                            paths.stream().map(path -> new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File(path, "add")).toList()));
                }
                String body = text.getText();
                String diff = "[" + UiMessages.text("view.changes.diff") + "]";
                String reveal = "[" + UiMessages.text("view.changes.reveal") + "]";
                int summary = body.indexOf("上記20ファイル（プロジェクト直下）");
                int first = body.indexOf(diff);
                int last = body.lastIndexOf(reveal);
                check(summary >= 0 && first > summary && last > first && last < body.indexOf("Verification:")
                        && !body.contains(UiMessages.text("view.changes.historyTitle", 20))
                        && answer.equals(renderer.messageTextAt(summary)),
                        "SWT: compact tracked rows within the original summary; copy is unchanged");
                if (browser == null) {
                    activateChangedFile(text, first);
                } else {
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                            const rows = document.querySelectorAll('#log article.assistant .prose, #log article.assistant .change-file-block');
                            const all = Array.from(rows, row => row.textContent).join('');
                            const list = [...document.querySelectorAll('#log article.assistant .inline-file-action')];
                            const names = [...document.querySelectorAll('#log article.assistant [role=link]')];
                            return document.querySelector('#log article.user .prose')?.textContent === 'Add %s'
                                && list.length === 40 && list.every(button => button.tabIndex === 0)
                                && list[0].getAttribute('aria-label').endsWith('history-test-1.txt')
                                && list[39].getAttribute('aria-label').endsWith('history-test-20.txt')
                                && names.filter(x => x.textContent.startsWith('history-test-')).length === 20
                                && !document.querySelector('#log article.changes')
                                && all.indexOf('上記20ファイル') < all.indexOf('A history-test-1.txt')
                                && all.indexOf('A history-test-20.txt') < all.indexOf('Verification:')
                                && document.querySelector('#log .change-file-block .bar span').textContent === 'text'
                                && [...document.querySelectorAll('#log .change-file-row')].every((row, i, allRows) =>
                                    !i || row.getBoundingClientRect().top > allRows[i - 1].getBoundingClientRect().top)
                                && document.documentElement.scrollWidth <= innerWidth + 1;
                            """.formatted(turn))), "WebView: 20 tracked rows inside the answer at narrow width");
                    drainAcknowledgment(display);
                    activateChangedFile(browser, 0);
                }
                await(display, () -> invoked[0].equals("diff:" + turn + ":history-test-1.txt"),
                        "first compare uses the originating turn");
                if (browser == null) activateChangedFile(text, last);
                else {
                    drainAcknowledgment(display);
                    activateChangedFile(browser, 39);
                }
                await(display, () -> invoked[0].equals("reveal:" + turn + ":history-test-20.txt"),
                        "last reveal uses the originating turn");
            }
        } finally {
            renderer.setChangedFileActions(null, null);
            shell.setSize(original);
        }
        System.out.println("PASS native compact 20-file Changed Files summary, history and live, narrow width: "
                + (browser == null ? "SWT" : "WebView"));
    }

    private static void activateChangedFile(StyledText text, int offset) {
        text.setSelection(offset);
        Event enter = new Event();
        enter.keyCode = SWT.CR;
        text.notifyListeners(SWT.KeyDown, enter);
    }

    private static void activateChangedFile(Browser browser, int index) {
        check(Boolean.TRUE.equals(browser.evaluate("""
                const selected = document.querySelectorAll('#log article.assistant .inline-file-action')[%d];
                if (!selected) return false;
                selected.focus();
                if (document.activeElement !== selected) return false;
                selected.click();
                return true;
                """.formatted(index))), "focus and activate inline change " + index);
    }

    // On GTK the synchronous BrowserFunction enqueues the acknowledgment
    // before the next DOM evaluation can observe a new row. Let that queued
    // callback complete before manually simulating a resync from this test.
    /** The main transcript fetches 20 turns. Older ones must remain inspectable
     * through the real request list without rewriting CLI source/search positions. */
    private static void checkHistoryReplay(Display display, String expected, ThreadHistoryDialog dialog,
            jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive archive, String question) throws Exception {
        var body = (HistoryConversation) field(dialog, "body").get(dialog);
        var source = (StyledText) field(body, "source").get(body);
        var replay = (Button) field(dialog, "replay").get(dialog);
        var fold = (Button) field(dialog, "fold").get(dialog);
        var original = (Button) field(body, "original").get(body);
        var search = (org.eclipse.swt.widgets.Text) field(dialog, "search").get(dialog);
        var hits = (org.eclipse.swt.widgets.Table) field(dialog, "hitTable").get(dialog);
        var status = (org.eclipse.swt.widgets.Label) field(dialog, "searchStatus").get(dialog);
        await(display, () -> source.getText().contains(question), "ordinary question on the selected turn");
        check(replay.getSelection() && fold.getSelection() && !original.getSelection()
                && !source.getText().contains("Read access:") && !source.getText().contains("context-mode is enabled")
                && !source.getText().contains("codex-eclipse-desktop-automation"), "replay defaults and source");
        var renderer = (ChatTranscriptRenderer) field(body, "renderer").get(body);
        var rows = renderer.displayPage(0, 10).rows();
        check(rows.size() == 3 && rows.get(0).source().equals(question)
                && rows.get(1).role().equals("activity") && rows.get(2).source().contains("修正済み"),
                "the history shows the original question, the recorded operations, then the answer");
        var clipboard = new Clipboard(display);
        try {
            if ("web".equals(expected)) {
                Composite host = (Composite) field(body, "host").get(body);
                await(display, () -> "web".equals(host.getData(MODE)), "history replay WebView");
                Browser browser = (Browser) ((StackLayout) host.getLayout()).topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const log = document.querySelector('#log');
                        return log.textContent.includes('見積もり') && !log.textContent.includes('Read access:')
                            && log.querySelector('article.activity') !== null;
                        """)), "history WebView contains the replay, not the decorated prompt");
                drainAcknowledgment(display);
                browser.execute("document.querySelector('article.user .copy-message').click()");
            } else {
                rows.getFirst().actions().stream().filter(a -> a.title().equals("copyMessage"))
                        .findFirst().orElseThrow().invoke().run();
            }
            await(display, () -> question.equals(clipboard.getContents(TextTransfer.getInstance())),
                    "copy keeps the quoted tag but not generated instructions");
            rows.getFirst().actions().stream().filter(a -> a.title().equals("copyConversation"))
                    .findFirst().orElseThrow().invoke().run();
            String copy = (String) clipboard.getContents(TextTransfer.getInstance());
            check(copy.contains(question) && copy.contains("修正済み") && !copy.contains("Read access:")
                    && !copy.contains("plugin-only update"), "copy conversation excludes generated controls");
        } finally {
            clipboard.dispose();
        }
        rows.get(1).actions().getFirst().invoke().run();
        check(renderer.displayPage(0, 10).rows().get(1).source().contains("plugin-only update"),
                "expand the actual recorded activity card");
        check(archive.search("plugin-only update", () -> false).hits().size() == 1,
                "operations in replay use the workspace supplement");
        search.setText("Read access:");
        search.notifyListeners(SWT.DefaultSelection, new Event());
        await(display, () -> status.getText().equals(UiMessages.text("history.search.none")), "no hidden hits");
        replay.setSelection(false);
        replay.notifyListeners(SWT.Selection, new Event());
        await(display, () -> source.getText().contains("Read access:") && hits.getItemCount() == 1, "CLI inspection");
        hits.setSelection(0);
        hits.notifyListeners(SWT.Selection, new Event());
        await(display, () -> "Read access:".equals(source.getSelectionText()), "exact CLI position");
        replay.setSelection(true);
        replay.notifyListeners(SWT.Selection, new Event());
        await(display, () -> !source.getText().contains("Read access:") && source.getText().contains("first result")
                && status.getText().equals(UiMessages.text("history.search.none")), "replay after raw search");
        check(!fold.getSelection() && hits.getItemCount() == 0 && !original.getSelection(),
                "clear CLI results without changing the independent fold choice");
        System.out.println("PASS native history replay: default, activity, CLI, search and clipboard");
    }

    private static void checkReplayQuestions() throws Exception {
        var scope = new jp.updateit.editroom.mcchappy.core.ProjectScope(null, List.of(), false);
        String injected = scope.augment("");
        var generated = Map.of("type", "text", "text", injected);
        var only = Map.of("type", "userMessage", "id", "auto", "content", List.of(generated));
        var empty = Map.of("type", "userMessage", "id", "empty", "content",
                List.of(Map.of("type", "text", "text", "")));
        var attachment = Map.of("type", "localImage", "path", "dummy.png");
        var unknown = Map.of("type", "futurePart", "caption", "保持");
        var mixed = Map.of("type", "userMessage", "id", "mixed", "content",
                List.of(generated, attachment, unknown));
        var ask = new HashMap<String, Object>();
        ask.put("type", "userMessage");
        ask.put("id", "user-1");
        ask.put("clientId", null);
        ask.put("content", List.of(Map.of("type", "text", "text", scope.augment("質問"), "meta", "keep")));
        var answer = Map.of("type", "agentMessage", "text", "回答");
        var turn = Map.<String, Object>of("id", "replay", "items", List.of(only, empty, mixed, ask, answer));
        var projected = HistoryReplay.project(turn, false, null);
        var items = (List<?>) projected.get("items");
        check(items.size() == 4 && items.get(0) == empty && items.get(3) == answer,
                "only questions emptied by removing generated text disappear");
        var kept = (Map<?, ?>) items.get(1);
        check("mixed".equals(kept.get("id")) && List.of(attachment, unknown).equals(kept.get("content")),
                "attachments and unrecognized content survive removal of automatic text");
        var question = (Map<?, ?>) items.get(2);
        check("user-1".equals(question.get("id")) && question.containsKey("clientId")
                && question.get("clientId") == null && question.get("content").equals(
                        List.of(Map.of("type", "text", "text", "質問", "meta", "keep"))),
                "keep question and part metadata, including explicit nulls");
        try (var archive = new jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive(true)) {
            var page = new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(List.of(
                    Map.of("id", "check", "items", List.of(only, answer))), null);
            archive.append(page, row -> HistoryReplay.project(row, false, null));
            String visible = archive.read("check", 0);
            String original = archive.original().read("check", 0);
            check(!visible.contains("You:") && visible.contains("回答")
                    && archive.search("Read access:", () -> false).hits().isEmpty(),
                    "no empty question heading or injected text in the replay index");
            check(original.contains("You:") && original.contains(injected)
                    && !archive.original().search("Read access:", () -> false).hits().isEmpty(),
                    "the CLI index still contains the unmodified automatic question");
        }
        System.out.println("PASS native replay question identity, empty/attachment parts and separate CLI search");
    }

    private static void checkHistoryOperations(Display display, String expected) throws Exception {
        checkReplayQuestions();
        Shell parent = new Shell(display);
        var dialog = new ThreadHistoryDialog(parent, null, new FileChangeSupport(), "history-test", null);
        try (var archive = new jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive(true)) {
            parent.open();
            dialog.open();
            var reload = (Button) field(dialog, "reload").get(dialog);
            await(display, reload::getEnabled, "activity fixture ready");
            var metadata = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot(
                    "history-test", "", "", "", "", List.of(), Map.of("ephemeral", false, "createdAt", 123,
                            "path", "/example/sessions/2026/12/15/rollout-test.jsonl"));
            var first = Map.<String, Object>of("id", "x", "type", "commandExecution",
                    "command", "first command", "aggregatedOutput", "first result");
            var last = Map.<String, Object>of("id", "y", "type", "commandExecution",
                    "command", "last command", "aggregatedOutput", "last result");
            String question = "見積もりを直して😀\n\n例: `<codex-eclipse-project-scope>`";
            String wire = jp.updateit.editroom.mcchappy.core.ContextModeInstructions.augment(
                    jp.updateit.editroom.mcchappy.core.DesktopAutomationPolicy.augment(
                            new jp.updateit.editroom.mcchappy.core.ProjectScope(null, List.of(), false).augment(question), false, false));
            var user = Map.of("type", "userMessage", "content", List.of(Map.of("type", "text", "text", wire)));
            var reply = Map.of("type", "agentMessage", "text", "回答 **修正済み**");
            var old = Map.<String, Object>of("id", "t4", "itemsView", "full", "status", "completed",
                    "items", List.of(user, last, first, reply));
            var many = new java.util.ArrayList<Map<String, Object>>();
            for (int i = 0; i < 12; i++) {
                many.add(Map.of("id", "repeated-" + i, "type", "commandExecution",
                        "command", "same command", "aggregatedOutput", "output " + i));
            }
            var oldCli = CodexActivityHistory.project(Map.of("items", many));
            check(oldCli.snapshot().operationCount() == 12
                    && oldCli.details().get("repeated-0").contains("output 0")
                    && oldCli.details().get("repeated-11").contains("output 11"),
                    "full CLI history retains distinct repeated calls beyond the old eight-item limit");
            var recorded = new TurnActivityTracker();
            var live = new CodexView.ActivityItems(recorded);
            live.item(first, true);
            recorded.event("Diff", "plugin-only update");
            live.item(last, true);
            var store = new TurnActivityStore(CodexPlugin.requireDefault().getStateLocation()
                    .append("activity-v1").toFile().toPath());
            String activeKey = CodexActivityHistory.key(metadata, "t4");
            var changed = new HashMap<String, Object>(metadata.raw());
            changed.put("id", "history-test");
            changed.put("path", "/example/archived_sessions/rollout-test.jsonl");
            var archived = jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot.fromMap(changed);
            check(activeKey.equals(CodexActivityHistory.key(archived, "t4")), "archive retains the rollout namespace");
            changed.put("path", "/other/archived_sessions/rollout-test.jsonl");
            var other = jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot.fromMap(changed);
            check(!activeKey.equals(CodexActivityHistory.key(other, "t4")), "CODEX_HOME is isolated");
            changed.put("ephemeral", true);
            var temporary = jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot.fromMap(changed);
            check(CodexActivityHistory.key(temporary, "t4") == null, "ephemeral activity is never persisted");
            var revised = new HashMap<String, Object>(old);
            var replacement = new HashMap<String, Object>(last);
            replacement.put("command", "different command");
            revised.put("items", List.of(user, replacement, first, reply));
            check(!CodexActivityHistory.identity(old).equals(CodexActivityHistory.identity(revised)),
                    "do not conflate a rewritten turn with the same positional IDs");
            store.write(activeKey, CodexActivityHistory.identity(old),
                    recorded.archive(), CodexActivityHistory.project(old));

            var pages = new HashMap<String, jp.updateit.editroom.mcchappy.core.ThreadDetailsPage>();
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            var metadataReads = new java.util.concurrent.atomic.AtomicInteger();
            var index = new ThreadHistoryDialog.ActivityPages("history-test", () -> true,
                    () -> {
                        check(Display.getCurrent() == null, "metadata reads off SWT");
                        metadataReads.incrementAndGet();
                        return CompletableFuture.completedFuture(metadata);
                    },
                    (cursor, items) -> {
                        check(Display.getCurrent() == null, "operation history reads off SWT");
                        reads.incrementAndGet();
                        return pages.get(cursor);
                    });
            for (int start = 0; start < 28; start += 4) {
                var turns = new java.util.ArrayList<Map<String, Object>>();
                for (int i = start; i < start + 4; i++) {
                    turns.add(i == 4 ? old : Map.of("id", "t" + i, "itemsView", "full",
                            "items", List.of(Map.of("type", "agentMessage", "text", "reply " + i))));
                }
                var page = new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(turns, start == 24 ? null : "p" + (start + 4));
                pages.put(start == 0 ? null : "p" + start, page);
                index.index(page);
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    try {
                        index.prepare(page, () -> false);
                        archive.append(page, turn -> HistoryReplay.project(turn, false, index));
                    } catch (java.io.IOException error) {
                        throw new java.io.UncheckedIOException(error);
                    }
                }).join();
            }
            field(dialog, "archive").set(dialog, archive);
            check(metadataReads.get() == 1, "one metadata request for all seven indexed pages");
            field(dialog, "activityPages").set(dialog, index);
            field(dialog, "complete").set(dialog, true);
            var refresh = ThreadHistoryDialog.class.getDeclaredMethod("refreshAll");
            refresh.setAccessible(true);
            refresh.invoke(dialog);
            var turns = (org.eclipse.swt.widgets.Table) field(dialog, "turns").get(dialog);
            turns.setSelection(23);
            turns.notifyListeners(SWT.Selection, new Event());
            var tabs = (org.eclipse.swt.custom.CTabFolder) field(dialog, "tabs").get(dialog);
            var operations = (StyledText) field(dialog, "activityText").get(dialog);
            checkHistoryReplay(display, expected, dialog, archive, question);
            check(reads.get() == 0, "the conversation tab does not fetch operations");
            tabs.setSelection((org.eclipse.swt.custom.CTabItem) field(dialog, "activityTab").get(dialog));
            tabs.notifyListeners(SWT.Selection, new Event());
            await(display, () -> operations.getText().contains("plugin-only update"), "turn 24 from the end");
            String text = operations.getText();
            check(text.startsWith(UiMessages.text("history.activity.count", 2)),
                    "keep the plugin event visible without counting it as a command");
            check(reads.get() == 1 && text.contains("first result") && text.contains("last result")
                    && text.indexOf("first result") < text.indexOf("plugin-only update")
                    && text.indexOf("plugin-only update") < text.indexOf("last result"),
                    "one targeted page reproduces the recorded order and details");
            check(archive.original().search("plugin-only update", () -> false).hits().isEmpty()
                    && archive.original().read("t4", 0).indexOf("last command") < archive.original().read("t4", 0).indexOf("first command"),
                    "CLI original and search keep their own order and text");
            turns.setSelection(0);
            turns.notifyListeners(SWT.Selection, new Event());
            await(display, () -> operations.getText().equals(UiMessages.text("history.activity.empty")),
                    "an empty turn has no stale operations");
            var split = new ThreadHistoryDialog.ActivityPages("history-test", () -> true,
                    () -> CompletableFuture.completedFuture(metadata),
                    (cursor, items) -> pages.get(cursor));
            var head = new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(
                    List.of(Map.of("id", "t4", "items", List.of(first))), "more", true);
            var tail = new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(
                    List.of(Map.of("id", "t4", "items", List.of(last))), null, true);
            pages.put(null, head);
            pages.put("more", tail);
            split.index(head);
            split.index(tail);
            check(split.load("t4", () -> false).snapshot().sections().size() == 2,
                    "legacy item pages preserve both operations without inventing extra rows");
            pages.put("more", new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(
                    List.of(Map.of("id", "changed", "items", List.of(last))), null, true));
            check(split.load("t4", () -> false) == null, "a changed cursor never displays another request");
            System.out.println("PASS native thread operations: 24th-latest turn, CLI search, split items, stale cursor");
        } finally {
            dialog.close();
            parent.dispose();
        }
    }

    private static void drainAcknowledgment(Display display) {
        boolean[] drained = {false};
        display.asyncExec(() -> drained[0] = true);
        await(display, () -> drained[0], "prior acknowledgment dispatched");
    }

    /** A different Eclipse tab may hide an ancestor rather than our transcript Composite. */
    private static void checkHiddenView(Display display) throws Exception {
        Shell shell = new Shell(display);
        try {
            shell.setSize(660, 450);
            shell.setLayout(new org.eclipse.swt.layout.FillLayout());
            Composite pane = new Composite(shell, SWT.NONE);
            pane.setLayout(new org.eclipse.swt.layout.FillLayout());
            Composite host = new Composite(pane, SWT.NONE);
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            StyledText text = new StyledText(host, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                shell.open();
                renderer.setAutoScrollEnabled(false);
                // With auto-scroll off, partial chunks are intentionally withheld by
                // the native renderer; committed output still updates the transcript.
                renderer.appendAssistant("本文\n\n".repeat(65));
                await(display, () -> "web".equals(host.getData(MODE)), "visible transcript loads");
                Browser browser = (Browser) stack.topControl;
                Object session = field(control, "session").get(control);
                Field sequence = field(session, "sequence");

                // Delay one genuine paint ACK while the user selects another view.
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const send = window.codexTranscriptEvent;
                        window.pendingViewAck = null;
                        window.codexTranscriptEvent = message => {
                            if (JSON.parse(message).type === 'ack') {
                                window.pendingViewAck = message;
                                window.codexTranscriptEvent = send;
                                return null;
                            }
                            return send(message);
                        };
                        return true;
                        """)), "delay a paint acknowledgment");
                renderer.appendAssistant("既存の更新");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("return !!window.pendingViewAck;")),
                        "ordinary update waiting for ACK");
                long parked = sequence.getLong(session);
                pane.setVisible(false);
                check(host.getVisible() && !host.isVisible(), "only an ancestor was hidden");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        window.codexTranscriptEvent(window.pendingViewAck);
                        return true;
                        """)), "in-flight acknowledgment reaches the hidden view");
                drainAcknowledgment(display);
                for (int i = 1; i <= 10; i++) {
                    renderer.appendAssistant("非表示の更新" + i);
                    drainAcknowledgment(display);
                    check(sequence.getLong(session) == parked, "no extra paint while the view is hidden");
                }
                check(text.getText().contains("非表示の更新10"), "SWT data continues to update");
                pane.setVisible(true);
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const log = document.getElementById('log');
                        return log.textContent.includes('非表示の更新10') && scrollY === 0;
                        """)), "resumed transcript with latest text but no auto-scroll");
                drainAcknowledgment(display);
                check(sequence.getLong(session) == parked + 1, "ten separate hidden updates require one paint");

                renderer.setAutoScrollEnabled(true);
                pane.setVisible(false);
                renderer.appendAssistant("追従の更新");
                drainAcknowledgment(display);
                check(sequence.getLong(session) == parked + 1, "auto-scroll does not force a hidden paint");
                pane.setVisible(true);
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.getElementById('log').textContent.includes('追従の更新')
                            && scrollY > 0 && scrollY + innerHeight >= document.documentElement.scrollHeight - 3;
                        """)), "auto-scroll follows to the latest content on return");
                drainAcknowledgment(display);

                // A different conversation must not wait behind the hidden-view policy.
                pane.setVisible(false);
                renderer.clear();
                renderer.appendAssistant("非表示のまま新しい会話");
                drainAcknowledgment(display);
                check(sequence.getLong(session) == parked + 3, "another conversation still replaces the old one");
                pane.setVisible(true);
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const log = document.getElementById('log');
                        return log.textContent.includes('非表示のまま新しい会話')
                            && !log.textContent.includes('非表示の更新');
                        """)), "the new conversation replaces the old one upon return");
                drainAcknowledgment(display);
                check(sequence.getLong(session) == parked + 3, "return needs no duplicate paint");
                // Closing the real widget clears the listeners on living ancestors.
            }
            check(pane.getListeners(SWT.Show).length == 0 && shell.getListeners(SWT.Deiconify).length == 0,
                    "return-to-view listeners are removed on close");
            System.out.println("PASS native hidden view: ten hidden updates, zero hidden paints, one after showing");
        } finally {
            shell.dispose();
        }
    }

    private static void clickPart(Browser browser, String key) {
        String label = MiniJson.stringify(UiMessages.text("view.web." + key));
        check(Boolean.TRUE.equals(browser.evaluate("""
                const buttons = document.querySelectorAll('#log article.assistant .tools button');
                const step = Array.from(buttons).find(button => button.textContent === %s);
                if (!step) return false;
                step.click();
                return true;
                """.formatted(label))), "missing continuation: " + key);
    }

    // Two independent boundaries: large UTF-8 with a tiny DOM, then a large
    // DOM in a small packet. Subsequent ACKs must arrive on the same browser.
    private static void checkLastHistoryTab(Display display) {
        Shell shell = new Shell(display);
        try {
            shell.setLayout(new org.eclipse.swt.layout.GridLayout());
            shell.setSize(600, 400);
            Composite host = new Composite(shell, SWT.NONE);
            host.setLayoutData(new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.FILL, true, true));
            StackLayout stack = new StackLayout();
            host.setLayout(stack);
            StyledText text = new StyledText(host, SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL);
            Button nextNative = new Button(shell, SWT.PUSH);
            nextNative.setText("Next Eclipse control");
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(host, text, renderer)) {
                shell.open();
                renderer.setAutoScrollEnabled(false);
                long first = -1;
                for (int i = 0; i < 70; i++) {
                    long row = renderer.appendHistoryItem(Role.COMMAND, "履歴", "操作履歴-" + i + "!", null);
                    if (i == 0) first = row;
                }
                control.historyPage(0, first);
                await(display, () -> "web".equals(host.getData(MODE)), "rendered history to check Tab traversal");
                Browser browser = (Browser) stack.topControl;
                check(browser.setFocus(), "WebView receives native keyboard focus");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.activeElement.tagName === 'ARTICLE'
                            && document.activeElement.textContent.includes('操作履歴-0!');
                        """)), "history starts with focused article");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        return document.activeElement.dispatchEvent(
                            new KeyboardEvent('keydown', {key:'Tab',bubbles:true,cancelable:true}));
                        """)), "forward Tab remains native while a later-page control is after the article");
                for (int start : new int[] {32, 64}) {
                    drainAcknowledgment(display);
                    check(Boolean.TRUE.equals(browser.evaluate("""
                            const nav = document.querySelector('#log article.history:last-child button');
                            if (!nav) return false;
                            nav.click();
                            return true;
                            """)), "next history window is available");
                    await(display, () -> Boolean.TRUE.equals(browser.evaluate(
                            "return document.activeElement.tagName === 'ARTICLE' && "
                            + "document.activeElement.textContent.includes('操作履歴-" + start + "!');")),
                            "history focuses the newly paged article " + start);
                }
                drainAcknowledgment(display);
                check(Boolean.TRUE.equals(browser.evaluate("""
                        return document.activeElement.dispatchEvent(
                            new KeyboardEvent('keydown', {key:'Tab',shiftKey:true,bubbles:true,cancelable:true}));
                        """)), "Shift+Tab can still reach the preceding history navigation control");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        return ['ctrlKey','altKey','metaKey'].every(key => document.activeElement.dispatchEvent(
                            new KeyboardEvent('keydown', {key:'Tab',[key]:true,bubbles:true,cancelable:true})));
                        """)), "modified Tab shortcuts on the history article are not intercepted");
                check(Boolean.FALSE.equals(browser.evaluate("""
                        return document.activeElement.dispatchEvent(
                            new KeyboardEvent('keydown', {key:'Tab',bubbles:true,cancelable:true}));
                        """)), "forward Tab from the final read-only history article is forwarded to SWT");
                await(display, nextNative::isFocusControl, "Tab reaches the next Eclipse control");
                System.out.println("PASS native last-history Tab returns to Eclipse");
            }
        } finally {
            shell.dispose();
        }
    }

    private static void thresholds(Display display) {
        NativeSearchExitAcceptance.check(display);
        class Client implements TranscriptBrowserSession.Client {
            boolean ready;
            int acks, reductions, resyncs;
            String failure;
            @Override public void ready() { ready = true; }
            @Override public void acknowledged() { acks++; }
            @Override public void shrink() { reductions++; }
            @Override public void resync() { resyncs++; }
            @Override public void failed(String reason) { failure = reason; }
            @Override public void event(Map<String, Object> event) { }
        }
        Shell shell = new Shell(display);
        shell.open();
        Client client = new Client();
        try (var session = new TranscriptBrowserSession(shell, false, client)) {
            session.start();
            await(display, () -> client.ready, "threshold fixture ready");
            Browser browser = session.browser();
            session.render(1, bytePacket(65_536));
            await(display, () -> client.acks == 1, "exactly 64 KiB accepted");
            session.render(1, bytePacket(65_537));
            check(client.reductions == 1, "64 KiB + 1 must request a smaller replay");
            session.render(1, bytePacket(1024));
            await(display, () -> client.acks == 2, "recovered from byte ceiling");
            session.render(1, nodePacket(5000));
            await(display, () -> client.acks == 3, "exactly 5000 DOM nodes accepted");
            session.render(1, nodePacket(5001));
            await(display, () -> client.reductions == 2, "5001 DOM nodes request a smaller replay");
            session.render(1, nodePacket(100));
            await(display, () -> client.acks == 4, "recovered from DOM ceiling");
            check(!browser.isDisposed() && session.browser() == browser && !WebTranscriptControl.sessionBlocked(),
                    "content limits must leave this browser and the IDE session available");
            System.out.println("PASS WebView limits: 65536/65537 UTF-8 bytes; 5000/5001 DOM nodes");

            // If the first frame never arrived, the full replay can still
            // discover that the document must be reduced.
            missOneThresholdPaint(browser);
            session.render(1, nodePacket(5001));
            await(display, () -> client.resyncs == 1 || client.failure != null, "missing frame requests resync");
            check(client.failure == null, "a single missed frame must not close the WebView");
            session.render(1, nodePacket(5001));
            await(display, () -> client.reductions == 3 || client.failure != null, "limit after resync requests shrink");
            check(client.failure == null, "resync must not exhaust the limit retry");
            session.render(1, nodePacket(100));
            await(display, () -> client.acks == 5, "ACK after resync and shrink");

            // Conversely, a lost reduced frame can be resynchronized once.
            session.render(1, bytePacket(65_537));
            check(client.reductions == 4, "ACK clears the earlier limit retry");
            missOneThresholdPaint(browser);
            session.render(1, bytePacket(1024));
            await(display, () -> client.resyncs == 2 || client.failure != null, "missing reduced frame requests resync");
            check(client.failure == null, "shrink must not exhaust the resync retry");
            session.render(1, bytePacket(1024));
            await(display, () -> client.acks == 6, "ACK after shrink and resync");
            check(!browser.isDisposed() && !WebTranscriptControl.sessionBlocked(), "mixed retries retain this browser");

            session.render(1, bytePacket(65_537));
            check(client.reductions == 5, "start a new reduced replay");
            session.render(1, bytePacket(65_537));
            check("content-limit".equals(client.failure) && browser.isDisposed()
                    && !WebTranscriptControl.sessionBlocked(), "repeated limit still falls back in this view");
            System.out.println("PASS WebView mixed recovery: resync then shrink, shrink then resync, and bounded fallback");
        } finally {
            shell.dispose();
        }
        checkQuotedContinuation(display);
    }

    private static void missOneThresholdPaint(Browser browser) {
        check(Boolean.TRUE.equals(browser.evaluate("""
                const bridge = window.codexTranscriptEvent;
                window.codexTranscriptEvent = message => {
                    if (JSON.parse(message).type === 'pull') {
                        window.codexTranscriptEvent = bridge;
                        return null;
                    }
                    return bridge(message);
                };
                return true;
                """)), "drop one ordinary frame without changing its contents");
    }

    private static Map<String, Object> bytePacket(int bytes) {
        // Account for the envelope that render() writes (all numbers are one digit).
        Map<String, Object> packet = new HashMap<>(Map.of("epoch", 1, "seq", 1, "v", 1));
        Map<String, Object> row = new HashMap<>(Map.of("id", "payload", "role", "assistant", "text", "あ"));
        packet.put("rows", List.of(row));
        int prefix = MiniJson.stringify(packet).getBytes(StandardCharsets.UTF_8).length;
        row.put("text", "あ" + "x".repeat(bytes - prefix));
        check(MiniJson.stringify(packet).getBytes(StandardCharsets.UTF_8).length == bytes, "exact byte fixture");
        return packet;
    }

    private static void checkSplitTableColumns(Display display) {
        Shell shell = new Shell(display);
        try {
            StackLayout stack = new StackLayout();
            shell.setLayout(stack);
            shell.setSize(520, 380);
            StyledText text = new StyledText(shell, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
            stack.topControl = text;
            try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
                 WebTranscriptControl control = WebTranscriptControl.install(shell, text, renderer)) {
                shell.open();
                String detail = "topic".repeat(2_100) + " _DETAIL_END";
                renderer.appendAssistant("| Source | Detail | Status |\n| --- | --- | --- |\n"
                        + "| first.txt | " + detail + " | DONE |\n| second.txt | later | READY |\n");
                await(display, () -> "web".equals(shell.getData(MODE)), "WebView for split table");
                Browser browser = (Browser) stack.topControl;
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        return document.querySelector('#log td')?.textContent === 'first.txt';
                        """)), "table on first page");
                String earlier = MiniJson.stringify(UiMessages.text("view.web.earlierPart"));
                String later = MiniJson.stringify(UiMessages.text("view.web.laterPart"));
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const buttons = Array.from(document.querySelectorAll('#log .tools button'));
                        return buttons.some(b => b.textContent === %s) && !buttons.some(b => b.textContent === %s);
                        """.formatted(later, earlier))), "first table page has no previous portion");
                drainAcknowledgment(display);
                clickPart(browser, "laterPart");
                await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                        const rows = document.querySelectorAll('#log tbody tr');
                        return rows.length === 2 && rows[1].firstElementChild.textContent === 'second.txt';
                        """)), "last table page displays the rest of the table");
                check(Boolean.TRUE.equals(browser.evaluate("""
                        const [source, detail, status] = document.querySelector('#log tbody tr').cells;
                        const buttons = Array.from(document.querySelectorAll('#log .tools button'));
                        return source.textContent === '' && detail.textContent.endsWith('_DETAIL_END')
                            && status.textContent === 'DONE' && buttons.some(b => b.textContent === %s)
                            && !buttons.some(b => b.textContent === %s);
                        """.formatted(earlier, later))), "table column labels and last navigation boundary");
                drainAcknowledgment(display);
                check(Boolean.TRUE.equals(browser.evaluate("""
                        document.querySelector('#log .bar button').click();
                        return true;
                        """)), "copy TSV from last table page");
                String complete = "Source\tDetail\tStatus\nfirst.txt\t" + detail
                        + "\tDONE\nsecond.txt\tlater\tREADY";
                var clipboard = new org.eclipse.swt.dnd.Clipboard(display);
                try {
                    var transfer = org.eclipse.swt.dnd.TextTransfer.getInstance();
                    await(display, () -> complete.equals(clipboard.getContents(transfer)),
                            "clipboard receives all columns of both table pages");
                } finally {
                    clipboard.dispose();
                }
                System.out.println("PASS native split table columns, full TSV and page boundaries");
            }
        } finally {
            shell.dispose();
        }
    }

    private static Map<String, Object> nodePacket(int nodes) {
        // One article, one prose div, and a separately appended text node per part.
        var block = Map.of("kind", "text", "parts", java.util.Collections.nCopies(nodes - 2, "x"));
        var row = Map.of("id", "nodes", "role", "assistant", "blocks", List.of(block));
        Map<String, Object> packet = new HashMap<>(Map.of("rows", List.of(row)));
        check(MiniJson.stringify(packet).getBytes(StandardCharsets.UTF_8).length < 32_768, "independent DOM fixture");
        return packet;
    }

    private static void checkHistoryOwnerDisposal(Display display) throws Exception {
        FileChangeSupport changes = new FileChangeSupport();
        Object history = field(changes, "turnHistory").get(changes);
        var listeners = (java.util.Collection<?>) field(history, "listeners").get(history);
        for (boolean ownerFirst : new boolean[] { true, false }) {
            Shell owner = new Shell(display);
            var dialog = new ThreadHistoryDialog(owner, null, changes, "disposal-test", null);
            try (var archive = new jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive()) {
                var directory = (java.nio.file.Path) field(archive, "directory").get(archive);
                owner.open();
                dialog.open();
                var reload = (Button) field(dialog, "reload").get(dialog);
                await(display, reload::getEnabled, "offline history ready for disposal test");
                archive.append(new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(List.of(
                        Map.of("id", "one", "items", List.of(Map.of("type", "agentMessage", "text", "合成履歴1"))),
                        Map.of("id", "two", "items", List.of(Map.of("type", "agentMessage", "text", "合成履歴2")))), null));
                field(dialog, "archive").set(dialog, archive);
                var refresh = ThreadHistoryDialog.class.getDeclaredMethod("refreshAll");
                refresh.setAccessible(true);
                refresh.invoke(dialog);
                var body = (HistoryConversation) field(dialog, "body").get(dialog);
                var source = (StyledText) field(body, "source").get(body);
                var turns = (org.eclipse.swt.widgets.Table) field(dialog, "turns").get(dialog);
                var generation = field(dialog, "renderGeneration");
                var cancelled = (java.util.concurrent.atomic.AtomicBoolean) field(dialog, "cancelled").get(dialog);
                await(display, () -> source.getText().contains("合成履歴2"), "synthetic archive displayed");
                check(listeners.size() == 1 && java.nio.file.Files.exists(directory),
                        "open history owns exactly one listener and a disk archive");

                // Hold a real archive page read in the worker as the native
                // parent shell closes. The UI must not wait for disk cleanup.
                synchronized (archive) {
                    turns.setSelection(1);
                    turns.notifyListeners(SWT.Selection, new Event());
                    long requested = generation.getLong(dialog);
                    Shell child = dialog.getShell();
                    if (!ownerFirst) dialog.close();
                    owner.dispose();
                    check(child.isDisposed(), "closing the owner disposes the history shell");
                    check(cancelled.get() && listeners.isEmpty(),
                            "owner dispose must cancel the history read and remove its listener");
                    dialog.close();
                    check(generation.getLong(dialog) == requested + 1,
                            "normal close and owner dispose perform cleanup only once");
                }
                await(display, () -> java.nio.file.Files.notExists(directory), "temporary history archive removed");
            } finally {
                dialog.close();
                if (!owner.isDisposed()) owner.dispose();
            }
        }
        System.out.println("PASS native history disposal: pending read, subscription, temporary pages and reopen");
    }

    private static void checkSourceSwitch(Display display, String expected, StyledText source, Button original,
            StackLayout stack, Composite host, StyledText transcript) {
        // Read farther down in Source on the same archived page.
        original.setSelection(true);
        original.notifyListeners(SWT.Selection, new Event());
        await(display, () -> source.getText().contains("履歴-69!"), "source view for reading-position fixture");
        int at = source.getText().indexOf("履歴-44!");
        source.setTopIndex(source.getLineAtOffset(at));
        check(source.getLine(source.getTopIndex()).equals("履歴-44!"), "source scrolled to a later item");
        original.setSelection(false);
        original.notifyListeners(SWT.Selection, new Event());
        if ("web".equals(expected)) {
            await(display, () -> "web".equals(host.getData(MODE)), "history mode-switch paint");
            Browser browser = (Browser) ((StackLayout) host.getLayout()).topControl;
            await(display, () -> Boolean.TRUE.equals(browser.evaluate("""
                    return document.querySelector('article.assistant .prose')?.textContent === '履歴-44!';
                    """)), "Markdown opens at the item being read in Source");
        } else {
            int line = transcript.getTopIndex();
            check(java.util.stream.IntStream.range(line, Math.min(line + 4, transcript.getLineCount()))
                    .anyMatch(i -> transcript.getLine(i).contains("履歴-44!")),
                    "SWT Markdown opens at the item being read in Source: " + line);
        }
        original.setSelection(true);
        original.notifyListeners(SWT.Selection, new Event());
        check(source.getLine(source.getTopIndex()).equals("履歴-44!"),
                "reopening Source keeps the raw text position");
        original.setSelection(false);
        original.notifyListeners(SWT.Selection, new Event());
        check(stack.topControl == host, "return without scrolling retains rendered history");
        System.out.println("PASS native history Source to Markdown position");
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

    private static void checkHistorySearchPageSelection(Display display) throws Exception {
        Shell parent = new Shell(display);
        var dialog = new ThreadHistoryDialog(parent, null, new FileChangeSupport(), "search-example", null);
        try (var archive = new jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive()) {
            parent.open();
            dialog.open();
            var reload = (Button) field(dialog, "reload").get(dialog);
            await(display, reload::getEnabled, "open the offline search-page fixture");
            field(dialog, "archive").set(dialog, archive);
            var refresh = ThreadHistoryDialog.class.getDeclaredMethod("refreshAll");
            refresh.setAccessible(true);
            String term = "共通🚀結果";
            String[] pages = {
                "冒頭ページ " + term,
                "中間ページ " + term + " と再掲 " + term,
                "最後ページ " + term
            };
            for (int i = 0; i < pages.length; i++) {
                archive.append(new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(List.of(
                        Map.of("id", "search-pages", "items",
                                List.of(Map.of("type", "agentMessage", "text", pages[i])))), null, i > 0));
            }
            refresh.invoke(dialog);
            var body = (HistoryConversation) field(dialog, "body").get(dialog);
            var source = (StyledText) field(body, "source").get(body);
            var original = (Button) field(body, "original").get(body);
            var search = (org.eclipse.swt.widgets.Text) field(dialog, "search").get(dialog);
            var hits = (org.eclipse.swt.widgets.Table) field(dialog, "hitTable").get(dialog);
            var jump = (org.eclipse.swt.widgets.Combo) field(dialog, "itemJump").get(dialog);
            var previous = (Button) field(dialog, "previous").get(dialog);
            var next = (Button) field(dialog, "next").get(dialog);

            search.setText(term);
            search.notifyListeners(SWT.DefaultSelection, new Event());
            await(display, () -> hits.getItemCount() == 4, "find repeated Japanese and emoji matches across three pages");
            Runnable secondMiddleHit = () -> {
                hits.setSelection(2);
                hits.notifyListeners(SWT.Selection, new Event());
            };
            secondMiddleHit.run();
            await(display, () -> original.getSelection() && source.getText().contains("中間ページ")
                    && source.getSelectionText().equals(term)
                    && source.getSelectionRange().x == source.getText().lastIndexOf(term),
                    "select the exact second occurrence on the middle page");
            check(jump.getSelectionIndex() == 1 && hits.getSelectionIndex() == 2
                    && previous.getEnabled() && next.getEnabled(), "item and result match the selected middle page");
            next.notifyListeners(SWT.Selection, new Event());
            await(display, () -> source.getText().contains("最後ページ") && !next.getEnabled(),
                    "go to the final page using the native next button");
            check(jump.getSelectionIndex() == -1 && hits.getSelectionIndex() == -1
                    && hits.getItemCount() == 4 && search.getText().equals(term) && source.getSelectionText().isEmpty(),
                    "moving forward must clear previous hit/item selections without clearing the search (item="
                            + jump.getSelectionIndex() + ", hit=" + hits.getSelectionIndex() + ")");
            previous.notifyListeners(SWT.Selection, new Event());
            await(display, () -> source.getText().contains("中間ページ"), "go back without reopening a stale selection");
            check(jump.getSelectionIndex() == -1 && hits.getSelectionIndex() == -1,
                    "returning to the page alone does not select the old hit");
            secondMiddleHit.run();
            await(display, () -> source.getSelectionText().equals(term)
                    && source.getSelectionRange().x == source.getText().lastIndexOf(term),
                    "the retained result can reopen the exact match");
            check(jump.getSelectionIndex() == 1 && hits.getSelectionIndex() == 2,
                    "reopening the match restores the corresponding item");
            previous.notifyListeners(SWT.Selection, new Event());
            await(display, () -> source.getText().contains("冒頭ページ") && !previous.getEnabled(),
                    "go to the first page using the native previous button");
            check(jump.getSelectionIndex() == -1 && hits.getSelectionIndex() == -1
                    && hits.getItemCount() == 4 && source.getSelectionText().isEmpty(),
                    "moving backward must clear previous hit/item selections too");
            System.out.println("PASS native history search selection stays consistent across previous/next pages");
        } finally {
            dialog.close();
            parent.dispose();
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void checkBlockedRuntimeHint(Display display) {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        Shell shell = new Shell(display);
        try {
            for (var language : List.of(UiLanguage.ENGLISH, UiLanguage.JAPANESE)) {
                store.setValue(PreferenceConstants.UI_LANGUAGE, language.preferenceValue());
                Composite parent = new Composite(shell, SWT.NONE);
                try {
                    new WebTranscriptPreference(parent, store, () -> { });
                    String message = preferenceStatus(parent);
                    String diagnostic = language == UiLanguage.JAPANESE ? "起動できませんでした" : "could not start";
                    check(message.contains("WebKitGTK") && message.contains(diagnostic),
                            "explain missing browser prerequisites when reopening Preferences: " + language);
                    check(store.getBoolean(PREF), "guidance does not change the preference");
                } finally {
                    parent.dispose();
                }
            }
            System.out.println("PASS native WebView runtime hint in English and Japanese");
        } finally {
            store.setToDefault(PreferenceConstants.UI_LANGUAGE);
            shell.dispose();
        }
    }

    private static String preferenceStatus(Composite host) {
        return Arrays.stream(host.getChildren()).filter(Label.class::isInstance)
                .map(Label.class::cast).map(Label::getText).collect(java.util.stream.Collectors.joining("\n"));
    }

    @Override public void stop() { }

    /** Synthetic, read-only responses over memory pipes. No server or account. */
    private static void checkCancelledHistoryLoad(Display display) throws Exception {
        var duration = java.time.Duration.ofSeconds(20);
        var constructor = jp.updateit.editroom.mcchappy.core.CodexAppServerClient.class.getDeclaredConstructor(
                jp.updateit.editroom.mcchappy.core.JsonRpcConnection.class, java.time.Duration.class, java.time.Duration.class);
        constructor.setAccessible(true);
        var service = new CodexUiService(() -> new jp.updateit.editroom.mcchappy.core.ProjectScope(null, List.of(), false));
        var process = new HistoryReadPipe();
        Shell parent = new Shell(display);
        try (service; var transport = new jp.updateit.editroom.mcchappy.core.JsonRpcConnection(process,
                new jp.updateit.editroom.mcchappy.core.JsonRpcListener() { })) {
            field(service, "client").set(service, constructor.newInstance(transport, duration, duration));
            parent.open();
            int requests = 0;
            for (String outcome : List.of("success", "failure", "dismissed", "real-failure")) {
                var dialog = new ThreadHistoryDialog(parent, service, new FileChangeSupport(), "fixture-" + outcome, null);
                try {
                    dialog.open();
                    var status = field(dialog, "status");
                    Button stop = (Button) field(dialog, "stop").get(dialog);
                    Button reload = (Button) field(dialog, "reload").get(dialog);
                    var turns = (org.eclipse.swt.widgets.Table) field(dialog, "turns").get(dialog);
                    var body = (HistoryConversation) field(dialog, "body").get(dialog);
                    var source = (StyledText) field(body, "source").get(body);
                    int first = ++requests;
                    await(display, () -> process.sent().size() >= first, "first normal history request");
                    process.result(first, Map.of("data", List.of(historyTurn("first", "保持本文 A"),
                            historyTurn("second", "保持本文 B")), "nextCursor", "next"));
                    int next = ++requests;
                    await(display, () -> turns.getItemCount() == 2 && process.sent().size() >= next,
                            "saved partial history and one waiting page");
                    // The first worker notification can select A before B arrives.
                    // Select B explicitly; the application is right to keep an existing selection.
                    turns.setSelection(0);
                    turns.notifyListeners(SWT.Selection, new Event());
                    await(display, () -> source.getText().contains("保持本文 B"), "read the newer of the saved pages");
                    if (!outcome.equals("real-failure")) {
                        stop.notifyListeners(SWT.Selection, new Event());
                        check(UiMessages.text("historyDetails.stopping").equals(status.get(dialog)),
                                "Stop must immediately report that the pending read is ending");
                        check(!stop.isEnabled() && !reload.isEnabled() && process.sent().size() == next,
                                "no parallel replacement request while the current page drains");
                        turns.setSelection(1);
                        turns.notifyListeners(SWT.Selection, new Event());
                        await(display, () -> source.getText().contains("保持本文 A"),
                                "already read pages remain selectable while stopping");
                    }
                    if (outcome.equals("dismissed")) {
                        Shell oldShell = dialog.getShell();
                        dialog.close();
                        process.result(next, Map.of("data", List.of(historyTurn("late", "表示してはいけない遅延本文"))));
                        drainAcknowledgment(display);
                        check(oldShell.isDisposed(), "a late reply cannot reopen the dismissed history view");
                        continue;
                    }
                    if (outcome.equals("success")) {
                        process.result(next, Map.of("data", List.of(historyTurn("late", "表示してはいけない遅延本文"))));
                    } else {
                        process.failure(next, "Synthetic read failure");
                    }
                    await(display, reload::getEnabled, "reload enabled as soon as the outstanding read finishes");
                    String message = (String) status.get(dialog);
                    if (outcome.equals("real-failure")) {
                        check(UiMessages.text("historyDetails.failed", "Synthetic read failure").equals(message),
                                "an actual read failure that was not stopped is still shown");
                    } else {
                        check(UiMessages.text("historyDetails.cancelled", 2).equals(message),
                                "a stopped read ends as partial history even on a late failure");
                        check(turns.getItemCount() == 2 && source.getText().contains("保持本文 A")
                                && !source.getText().contains("表示してはいけない遅延本文"),
                                "a late reply does not add rows or replace the selected old page");
                    }
                } finally {
                    dialog.close();
                }
            }
            System.out.println("PASS native history stop: pending response, error, retained pages, close and reopen");
            checkDelayedHistoryMetadata(display, parent, service, process);
        } finally {
            parent.dispose();
        }
    }

    private static void checkDelayedHistoryMetadata(Display display, Shell parent, CodexUiService service,
            HistoryReadPipe process) throws Exception {
        var full = new HashMap<>(historyTurn("full", "完全なターン"));
        full.put("itemsView", "full");
        for (String action : List.of("stop", "close", "fail")) {
            String thread = "metadata-" + action;
            var dialog = new ThreadHistoryDialog(parent, service, new FileChangeSupport(), thread, null);
            try {
                int first = process.sent().size() + 1;
                dialog.open();
                var stop = (Button) field(dialog, "stop").get(dialog);
                var reload = (Button) field(dialog, "reload").get(dialog);
                var replay = (Button) field(dialog, "replay").get(dialog);
                var turns = (org.eclipse.swt.widgets.Table) field(dialog, "turns").get(dialog);
                await(display, () -> process.sent().size() >= first, "first history page");
                process.result(first, Map.of("data", List.of(historyTurn("kept", "保持本文")), "nextCursor", "more"));
                await(display, () -> process.sent().size() >= first + 1 && replay.isEnabled(), "partial history");
                if (action.equals("stop")) {
                    replay.setSelection(false);
                    replay.notifyListeners(SWT.Selection, new Event());
                }
                process.result(first + 1, Map.of("data", List.of(full)));
                int metadata = first + 2;
                await(display, () -> process.sent().size() >= metadata, "supplement metadata pending");
                check("thread/read".equals(MiniJson.parseObject(process.sent().get(metadata - 1)).get("method")),
                        "the full turn triggered metadata, not another history page");
                var archive = (jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive) field(dialog, "archive").get(dialog);
                var dir = (java.nio.file.Path) field(archive, "directory").get(archive);
                var raw = (java.nio.file.Path) field(archive.original(), "directory").get(archive.original());
                if (action.equals("close")) {
                    dialog.close();
                    await(display, () -> java.nio.file.Files.notExists(dir) && java.nio.file.Files.notExists(raw),
                            "close releases both indexes before the metadata reply");
                } else if (action.equals("stop")) {
                    stop.notifyListeners(SWT.Selection, new Event());
                    await(display, reload::getEnabled, "stop finishes before the metadata reply with replay off");
                    check(turns.getItemCount() == 1 && archive.original().read("kept", 0).contains("保持本文"),
                            "stop preserves the previous page only");
                    reload.notifyListeners(SWT.Selection, new Event());
                    await(display, () -> process.sent().size() >= metadata + 1, "reload without awaiting stale RPC");
                    process.result(metadata + 1, Map.of("data", List.of(historyTurn("new", "再読込"))));
                    await(display, reload::getEnabled, "replacement history is complete");
                } else {
                    process.failure(metadata, "Optional metadata unavailable");
                    await(display, reload::getEnabled, "metadata failure falls back to CLI history");
                    check(turns.getItemCount() == 2 && archive.read("full", 0).contains("完全なターン"),
                            "an unavailable supplement never hides the CLI turn");
                    continue;
                }
                process.result(metadata, Map.of("thread", Map.of("id", thread)));
                drainAcknowledgment(display);
                if (action.equals("stop")) {
                    var reloaded = (jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive) field(dialog, "archive").get(dialog);
                    check(reloaded != archive && reloaded.progress().turnCount() == 1
                            && reloaded.read("new", 0).contains("再読込"), "late metadata cannot replace a reload");
                }
            } finally {
                dialog.close();
            }
        }
        var history = CodexPlugin.requireDefault().activityHistory();
        history.setEnabled(false);
        try {
            var disabled = new ThreadHistoryDialog.ActivityPages("disabled", () -> true,
                    () -> { throw new AssertionError("disabled history must not request metadata"); },
                    (cursor, items) -> null);
            disabled.prepare(new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(List.of(full), null), () -> false);
        } finally {
            history.setEnabled(true);
        }
        System.out.println("PASS native delayed history metadata: stop, reload, close, cleanup, CLI fallback");
    }

    private static Map<String, Object> historyTurn(String id, String text) {
        return Map.of("id", id, "items", List.of(Map.of("type", "agentMessage", "text", text)));
    }

    /** The application transport only sees a Process-shaped pair of in-memory streams. */
    private static final class HistoryReadPipe extends Process {
        private final java.io.ByteArrayOutputStream requests = new java.io.ByteArrayOutputStream();
        private final java.io.PipedInputStream replies = new java.io.PipedInputStream(16384);
        private final java.io.PipedOutputStream responses = new java.io.PipedOutputStream(replies);
        private final java.util.concurrent.CompletableFuture<Process> exited = new java.util.concurrent.CompletableFuture<>();

        HistoryReadPipe() throws java.io.IOException { }
        List<String> sent() {
            String text = requests.toString(StandardCharsets.UTF_8);
            return text.substring(0, text.lastIndexOf('\n') + 1).lines().toList();
        }
        void result(int request, Map<String, Object> data) throws java.io.IOException { reply(request, "result", data); }
        void failure(int request, String error) throws java.io.IOException {
            reply(request, "error", Map.of("code", -32000, "message", error));
        }
        private void reply(int request, String key, Object payload) throws java.io.IOException {
            var call = MiniJson.parseObject(sent().get(request - 1));
            check(Set.of("thread/turns/list", "thread/read").contains(call.get("method")),
                    "only read-only history RPCs are called");
            responses.write((MiniJson.stringify(Map.of("jsonrpc", "2.0", "id", call.get("id"), key, payload)) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            responses.flush();
        }
        @Override public java.io.OutputStream getOutputStream() { return requests; }
        @Override public java.io.InputStream getInputStream() { return replies; }
        @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
        @Override public java.util.concurrent.CompletableFuture<Process> onExit() { return exited; }
        @Override public int waitFor() throws InterruptedException {
            try { exited.get(); return 0; }
            catch (java.util.concurrent.ExecutionException error) { throw new IllegalStateException(error); }
        }
        @Override public int exitValue() { if (!exited.isDone()) throw new IllegalThreadStateException(); return 0; }
        @Override public void destroy() {
            if (!exited.complete(this)) return;
            try { responses.close(); } catch (java.io.IOException ignored) { }
        }
    }
}
