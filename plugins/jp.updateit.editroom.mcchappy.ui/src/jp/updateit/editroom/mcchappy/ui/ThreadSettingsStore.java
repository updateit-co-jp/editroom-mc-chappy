package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/** Persists the last model and reasoning effort used by each Codex thread. */
final class ThreadSettingsStore {
    private static final int MAX_ENTRIES = 2_000;
    private static final String SEPARATOR = ".";

    private final Path file;
    private final Properties values = new Properties();
    private boolean loaded;

    ThreadSettingsStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("Thread settings store path must not be null");
        }
        this.file = file.toAbsolutePath().normalize();
    }

    synchronized Optional<Settings> get(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return Optional.empty();
        }
        ensureLoaded();
        return decode(values.getProperty(threadId));
    }

    synchronized void put(String threadId, String model, String reasoningEffort) {
        if (threadId == null || threadId.isBlank() || model == null || model.isBlank()) {
            return;
        }
        ensureLoaded();
        values.setProperty(threadId, encode(new Settings(model, reasoningEffort, System.currentTimeMillis())));
        prune();
        save();
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (!Files.isRegularFile(file)) {
            return;
        }
        try (InputStream input = Files.newInputStream(file)) {
            values.load(input);
        } catch (IOException | IllegalArgumentException error) {
            CodexPlugin.logError("Unable to read saved Codex thread settings", error);
            values.clear();
        }
    }

    private void prune() {
        if (values.size() <= MAX_ENTRIES) {
            return;
        }
        List<Entry> entries = new ArrayList<>();
        for (String threadId : values.stringPropertyNames()) {
            long timestamp = decode(values.getProperty(threadId)).map(Settings::timestamp).orElse(0L);
            entries.add(new Entry(threadId, timestamp));
        }
        entries.sort(Comparator.comparingLong(Entry::timestamp));
        int removeCount = entries.size() - MAX_ENTRIES;
        for (int index = 0; index < removeCount; index++) {
            values.remove(entries.get(index).threadId());
        }
    }

    private void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream output = Files.newOutputStream(temporary)) {
                values.store(output, "EDITROOM-mc-chappy thread model settings");
            }
            try {
                Files.move(temporary, file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveFailure) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            CodexPlugin.logError("Unable to save Codex thread settings", error);
        }
    }

    private static String encode(Settings settings) {
        return encodePart(settings.model()) + SEPARATOR
                + encodePart(settings.reasoningEffort()) + SEPARATOR
                + settings.timestamp();
    }

    private static Optional<Settings> decode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String[] parts = raw.split("\\.", -1);
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            String model = decodePart(parts[0]);
            String effort = decodePart(parts[1]);
            long timestamp = Long.parseLong(parts[2]);
            if (model.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new Settings(model, effort.isBlank() ? null : effort, timestamp));
        } catch (IllegalArgumentException error) {
            return Optional.empty();
        }
    }

    private static String encodePart(String value) {
        String safe = value == null ? "" : value;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(safe.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodePart(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    record Settings(String model, String reasoningEffort, long timestamp) {
    }

    private record Entry(String threadId, long timestamp) {
    }
}
