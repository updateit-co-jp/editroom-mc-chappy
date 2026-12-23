package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;

import jp.updateit.editroom.mcchappy.core.CodexCommand;

public final class ContextModeRuntimeTestMain {
    private ContextModeRuntimeTestMain() {
    }

    public static void main(String[] args) {
        MemoryPreferenceStore legacy = new MemoryPreferenceStore();
        legacy.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, true);
        PreferenceMigrations.apply(legacy);
        assertFalse(legacy.getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED),
                "0.7.7 migration must disable a previously enabled context-mode setting");
        assertTrue(legacy.getBoolean(PreferenceConstants.CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED),
                "0.7.7 migration must record completion");

        legacy.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, true);
        PreferenceMigrations.apply(legacy);
        assertTrue(legacy.getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED),
                "a user must be able to re-enable context-mode after the one-time migration");

        MemoryPreferenceStore previous = new MemoryPreferenceStore();
        previous.setValue(PreferenceConstants.CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED, true);
        previous.setValue(PreferenceConstants.CHAT_WEB_BUNDLED_FONT, true);
        previous.setValue(PreferenceConstants.CHAT_FONT, "saved family and height");
        PreferenceMigrations.apply(previous);
        assertFalse(previous.getBoolean(PreferenceConstants.CHAT_WEB_BUNDLED_FONT),
                "the legacy code-only default must not replace a custom body font");
        assertEquals("saved family and height", previous.getString(PreferenceConstants.CHAT_FONT),
                "the original system font must be retained");
        previous.setValue(PreferenceConstants.CHAT_WEB_BUNDLED_FONT, true);
        PreferenceMigrations.apply(previous);
        assertTrue(previous.getBoolean(PreferenceConstants.CHAT_WEB_BUNDLED_FONT),
                "the user can opt into the bundled font for the whole transcript");

        assertFalse(ContextModeRuntime.supportedLauncherForTest(Path.of("C:/managed-codex/0.144.4/codex.exe")),
                "codex.exe must not be accepted as a context-mode package runner");
        assertTrue(ContextModeRuntime.supportedLauncherForTest(Path.of("C:/node/npx.cmd")),
                "npx.cmd must be accepted");
        assertTrue(ContextModeRuntime.supportedLauncherForTest(Path.of("C:/bun/bunx.cmd")),
                "bunx.cmd must be accepted");
        assertTrue(ContextModeRuntime.supportedLauncherForTest(Path.of("C:/bun/bun.exe")),
                "bun.exe must be accepted");
        assertTrue(ContextModeRuntime.supportedLauncherForTest(Path.of("C:/bin/context-mode.exe")),
                "context-mode.exe must be accepted");
        assertFalse(ContextModeRuntime.windowsNativeLauncherForTest(Path.of("C:/node/npx.cmd")),
                "Windows must not inject npx.cmd into Codex CLI config overrides");
        assertFalse(ContextModeRuntime.windowsNativeLauncherForTest(Path.of("C:/bun/bunx.cmd")),
                "Windows must not inject bunx.cmd into Codex CLI config overrides");
        assertTrue(ContextModeRuntime.windowsNativeLauncherForTest(Path.of("C:/bun/bun.exe")),
                "Windows must permit direct bun.exe startup");
        assertTrue(ContextModeRuntime.windowsNativeLauncherForTest(Path.of("C:/bin/context-mode.exe")),
                "Windows must permit direct context-mode.exe startup");

        List<String> npx = ContextModeRuntime.packageLaunchCommandForTest(
                Path.of("C:/Program Files/nodejs/npx.cmd"), "context-mode@latest");
        assertEquals("cmd.exe", npx.get(0), "Windows npx must use cmd.exe");
        assertContains(npx.get(4), "--yes context-mode@latest", "npx must receive --yes");

        List<String> bunx = ContextModeRuntime.packageLaunchCommandForTest(
                Path.of("C:/Users/test/.bun/bin/bunx.cmd"), "context-mode@latest");
        assertEquals("cmd.exe", bunx.get(0), "Windows bunx must use cmd.exe");
        assertNotContains(bunx.get(4), "--yes", "bunx must not receive the npx-only --yes flag");

        List<String> bun = ContextModeRuntime.packageLaunchCommandForTest(
                Path.of("C:/Users/test/.bun/bin/bun.exe"), "context-mode@latest");
        assertEquals(List.of("C:/Users/test/.bun/bin/bun.exe", "x", "context-mode@latest"), bun,
                "bun must use its x subcommand");

        List<String> overrides = ContextModeRuntime.configOverridesForTest(
                Path.of("C:/Program Files/Bun/bun.exe"),
                "context-mode@latest",
                Path.of("C:/develop/ws/.metadata/.plugins/jp.updateit.editroom.mcchappy.ui/context-mode"));
        for (String override : overrides) {
            assertNotContains(override, "\"", "Windows-safe config override must not contain nested double quotes");
            assertNotContains(override, "--yes", "Windows-safe Bun config must not leak npx-only --yes");
        }
        assertContains(overrides.get(0), "command='''C:/Program Files/Bun/bun.exe'''",
                "Bun command must use compact TOML literal quoting");
        assertContains(overrides.get(1), "args=['''x''','''context-mode@latest''']",
                "Bun args must remain one compact config value");

        String previousOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows 11");
            List<String> appServer = CodexCommand.appServerCommands(
                    "C:/managed-codex/0.144.4/codex.exe", overrides).get(0);
            assertEquals("C:/managed-codex/0.144.4/codex.exe", appServer.get(0),
                    "managed Codex executable must remain the process executable");
            assertEquals("app-server", appServer.get(appServer.size() - 1),
                    "App Server subcommand must remain the final top-level argument");
            assertFalse(appServer.stream().anyMatch("--yes"::equals),
                    "npx-only --yes must never become a top-level Codex CLI argument");
        } finally {
            if (previousOs == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", previousOs);
            }
        }

        try {
            ContextModeRuntime.packageLaunchCommandForTest(
                    Path.of("C:/managed-codex/0.144.4/codex.exe"), "context-mode@latest");
            throw new AssertionError("codex.exe must be rejected instead of receiving --yes");
        } catch (IllegalArgumentException expected) {
            assertContains(expected.getMessage(), "Unsupported context-mode package runner",
                    "unsupported runner error must be explicit");
        }

        System.out.println("CONTEXT MODE RUNTIME REGRESSION PASSED");
    }

    private static final class MemoryPreferenceStore implements IPreferenceStore {
        private final Map<String, String> values = new HashMap<>();

        @Override
        public String getString(String key) {
            return values.getOrDefault(key, "");
        }

        @Override
        public int getInt(String key) {
            String value = values.get(key);
            return value == null || value.isBlank() ? 0 : Integer.parseInt(value);
        }

        @Override
        public boolean getBoolean(String key) {
            return Boolean.parseBoolean(values.getOrDefault(key, "false"));
        }

        @Override
        public void setValue(String key, String value) {
            values.put(key, value == null ? "" : value);
        }
    }

    private static void assertTrue(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
    }

    private static void assertFalse(boolean value, String message) {
        assertTrue(!value, message);
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (!expected.equals(actual)) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertContains(String value, String expected, String message) {
        if (value == null || !value.contains(expected)) {
            throw new AssertionError(message + ": " + value);
        }
    }

    private static void assertNotContains(String value, String unexpected, String message) {
        if (value != null && value.contains(unexpected)) {
            throw new AssertionError(message + ": " + value);
        }
    }
}
