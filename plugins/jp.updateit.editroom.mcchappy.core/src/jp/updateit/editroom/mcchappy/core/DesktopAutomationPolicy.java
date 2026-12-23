package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Controls the desktop- and browser-automation plugins that the Codex desktop app
 * enables in the shared {@code ~/.codex/config.toml} for Eclipse-launched App Servers.
 *
 * <p>With those plugins loaded, the model tried to inspect files by driving other
 * GUI applications (for example VS Code to read a file's encoding) and each step
 * raised an approval dialog. Both groups are therefore off by default and can be
 * enabled in Preferences, e.g. when a prompt should open a browser to test a page.
 * Disabling applies only to this process; the user's config file is not modified,
 * and an override for a plugin that is not installed is ignored by Codex.
 */
public final class DesktopAutomationPolicy {
    /** Bundled plugins that operate other applications' windows. */
    public static final List<String> COMPUTER_USE_PLUGINS = List.of(
            "computer-use@openai-bundled",
            "unified-computer-use@openai-bundled");
    /** Bundled plugins that drive a web browser. */
    public static final List<String> BROWSER_PLUGINS = List.of(
            "browser@openai-bundled",
            "chrome@openai-bundled");

    private static final String START = "<codex-eclipse-desktop-automation>";
    private static final String END = "</codex-eclipse-desktop-automation>";

    private static final List<String> SUFFIXES = List.of(
            augment("", false, false), augment("", true, false), augment("", false, true), augment("", true, true));

    private DesktopAutomationPolicy() {
    }

    /**
     * Codex splits {@code -c} keys on dots without TOML quoting, so the plugin id
     * must stay unquoted; a quoted segment silently matches nothing. Enabled groups
     * produce no override and keep whatever the user's config.toml says.
     */
    public static List<String> configOverrides(boolean computerUseEnabled, boolean browserEnabled) {
        List<String> disabled = new ArrayList<>();
        if (!computerUseEnabled) {
            disabled.addAll(COMPUTER_USE_PLUGINS);
        }
        if (!browserEnabled) {
            disabled.addAll(BROWSER_PLUGINS);
        }
        return disabled.stream()
                .map(plugin -> "plugins." + plugin + ".enabled=false")
                .toList();
    }

    /** Only strip our exact suffix immediately following our generated scope.
     * A user can quote these tags (or the entire rule) as ordinary Markdown. */
    static String stripAfterScope(String message, String scopeEnd) {
        if (message == null || !message.endsWith(END)) return message;
        for (String suffix : SUFFIXES) {
            if (message.endsWith(scopeEnd + suffix)) return message.substring(0, message.length() - suffix.length());
        }
        return message;
    }

    /** Appends the matching usage rule; idempotent for an already augmented prompt. */
    public static String augment(String prompt, boolean computerUseEnabled, boolean browserEnabled) {
        String original = prompt == null ? "" : prompt;
        if (original.contains(START)) {
            return original;
        }
        StringBuilder rule = new StringBuilder("\n\n").append(START).append('\n');
        if (!computerUseEnabled) {
            rule.append("Do not launch, focus or operate other desktop applications ")
                    .append("(for example VS Code or Notepad) and do not use UI automation.\n");
        }
        if (!browserEnabled) {
            rule.append("Do not open or operate a web browser.\n");
        }
        if (computerUseEnabled || browserEnabled) {
            rule.append("Use ")
                    .append(computerUseEnabled && browserEnabled ? "desktop or browser"
                            : computerUseEnabled ? "desktop" : "browser")
                    .append(" automation only when the user explicitly asks for it (for example to test ")
                    .append("or check an application or page), never to read, inspect or edit workspace files.\n");
        }
        rule.append("Read, inspect and edit workspace files with the eclipse_workspace tools and the ")
                .append("normal file tools inside Eclipse.\n");
        return original + rule.append(END);
    }
}
