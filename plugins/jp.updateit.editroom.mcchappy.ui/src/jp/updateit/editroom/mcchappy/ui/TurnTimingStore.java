package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.Properties;

/** Persists client-observed turn durations so resumed conversations retain timing labels. */
final class TurnTimingStore {
    private static final int MAX_ENTRIES = 2_000;

    private final Path file;
    private final Properties values = new Properties();
    private boolean loaded;

    TurnTimingStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("Timing store path must not be null");
        }
        this.file = file.toAbsolutePath().normalize();
    }

    synchronized OptionalLong get(String threadId, String turnId) {
        ensureLoaded();
        String raw = values.getProperty(key(threadId, turnId));
        if (raw == null || raw.isBlank()) {
            return OptionalLong.empty();
        }
        int separator = raw.indexOf(',');
        String millis = separator < 0 ? raw : raw.substring(0, separator);
        try {
            return OptionalLong.of(Math.max(0L, Long.parseLong(millis)));
        } catch (NumberFormatException ignored) {
            return OptionalLong.empty();
        }
    }

    synchronized void put(String threadId, String turnId, long elapsedMillis) {
        if (threadId == null || threadId.isBlank() || turnId == null || turnId.isBlank()) {
            return;
        }
        ensureLoaded();
        values.setProperty(key(threadId, turnId),
                Math.max(0L, elapsedMillis) + "," + System.currentTimeMillis());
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
            CodexPlugin.logError("Unable to read saved Codex turn timings", error);
            values.clear();
        }
    }

    private void prune() {
        if (values.size() <= MAX_ENTRIES) {
            return;
        }
        List<Entry> entries = new ArrayList<>();
        for (String name : values.stringPropertyNames()) {
            String raw = values.getProperty(name, "");
            int separator = raw.indexOf(',');
            long timestamp = 0L;
            if (separator >= 0 && separator + 1 < raw.length()) {
                try {
                    timestamp = Long.parseLong(raw.substring(separator + 1));
                } catch (NumberFormatException ignored) {
                    timestamp = 0L;
                }
            }
            entries.add(new Entry(name, timestamp));
        }
        entries.sort(Comparator.comparingLong(Entry::timestamp));
        int removeCount = entries.size() - MAX_ENTRIES;
        for (int i = 0; i < removeCount; i++) {
            values.remove(entries.get(i).key());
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
                values.store(output, "EDITROOM-mc-chappy turn timings");
            }
            try {
                Files.move(temporary, file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveFailure) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            CodexPlugin.logError("Unable to save Codex turn timings", error);
        }
    }

    private static String key(String threadId, String turnId) {
        return String.valueOf(threadId) + '/' + String.valueOf(turnId);
    }

    private record Entry(String key, long timestamp) {
    }
}
