package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;

public final class ThreadSettingsStoreTestMain {
    private ThreadSettingsStoreTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("codex-thread-settings-");
        Path file = directory.resolve("thread-settings.properties");
        try {
            ThreadSettingsStore store = new ThreadSettingsStore(file);
            store.put("thread-1", "gpt-history", "high");
            ThreadSettingsStore.Settings saved = store.get("thread-1")
                    .orElseThrow(() -> new AssertionError("saved thread settings are missing"));
            require("gpt-history".equals(saved.model()), "model was not saved");
            require("high".equals(saved.reasoningEffort()), "reasoning effort was not saved");

            ThreadSettingsStore reloaded = new ThreadSettingsStore(file);
            ThreadSettingsStore.Settings restored = reloaded.get("thread-1")
                    .orElseThrow(() -> new AssertionError("thread settings were not reloaded"));
            require("gpt-history".equals(restored.model()), "model was not restored");
            require("high".equals(restored.reasoningEffort()), "reasoning effort was not restored");

            reloaded.put("thread-2", "gpt-default", null);
            ThreadSettingsStore.Settings withoutEffort = reloaded.get("thread-2")
                    .orElseThrow(() -> new AssertionError("model-only settings are missing"));
            require("gpt-default".equals(withoutEffort.model()), "model-only setting changed");
            require(withoutEffort.reasoningEffort() == null, "null effort must remain null");

            reloaded.put("thread-empty", "", "medium");
            require(reloaded.get("thread-empty").isEmpty(), "blank model must not be persisted");
            System.out.println("THREAD SETTINGS STORE TEST PASSED");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
