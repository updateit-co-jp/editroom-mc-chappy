package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
            checkIndependentViews(directory, file);
            checkFailedUpdates(directory);
            System.out.println("THREAD SETTINGS STORE TEST PASSED");
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void checkIndependentViews(Path dir, Path file) throws Exception {
        var a = new ThreadSettingsStore(file);
        var b = new ThreadSettingsStore(dir.resolve(".").resolve(file.getFileName()));
        Path projects = dir.resolve("projects.properties");
        var pa = new ThreadProjectStore(projects);
        var pb = new ThreadProjectStore(projects);
        require(a.get("A").isEmpty() && b.get("B").isEmpty()
                && pa.get("A").isEmpty() && pb.get("B").isEmpty(), "both windows loaded before any update");
        a.put("A", "model-A", "high");
        pa.put("A", List.of("Core"));
        b.put("B", "model-B", "medium");
        pb.put("B", List.of("UI"));
        require(b.get("A").orElseThrow().model().equals("model-A") && a.get("B").isPresent()
                && pb.get("A").orElseThrow().equals(List.of("Core")) && pa.get("B").isPresent(),
                "old views must see each other's settings");
        pa.put("A", List.of());
        a.put("A", "model-updated", null);
        // Read independent copies, not the shared in-memory snapshots.
        var sd = new ThreadSettingsStore(Files.copy(file, dir.resolve("verify-settings.properties")));
        var pd = new ThreadProjectStore(Files.copy(projects, dir.resolve("verify-projects.properties")));
        require(sd.get("A").orElseThrow().model().equals("model-updated")
                && sd.get("B").orElseThrow().reasoningEffort().equals("medium")
                && pd.get("A").orElseThrow().isEmpty() && pd.get("B").orElseThrow().equals(List.of("UI")),
                "updated A and original B must survive on disk; empty projects is not a missing record");
    }

    private static void checkFailedUpdates(Path dir) throws Exception {
        Path malformed = dir.resolve("malformed.properties");
        String contents = "setting=" + (char) 92 + "uZZZZ";
        Files.writeString(malformed, contents);
        var store = new ThreadSettingsStore(malformed);
        store.put("blocked", "model", null);
        require(store.get("blocked").isEmpty() && Files.readString(malformed).equals(contents),
                "a failed load must not erase the existing file");
        Files.delete(malformed);
        store.put("ok", "model", null);
        require(store.get("ok").isPresent(), "retry when the original read failure clears");

        Path dest = dir.resolve("failed-save.properties");
        var failing = new ThreadSettingsStore(dest);
        require(failing.get("missing").isEmpty(), "initialize empty store");
        Files.createDirectory(dest);
        Files.writeString(dest.resolve("keep"), "existing data");
        failing.put("not-saved", "model", null);
        require(failing.get("not-saved").isEmpty() && Files.readString(dest.resolve("keep")).equals("existing data"),
                "failed save must not publish unsaved changes or remove the destination");
        try (var files = Files.list(dir)) {
            require(files.noneMatch(path -> path.getFileName().toString().endsWith(".tmp")), "no stale temp file");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
