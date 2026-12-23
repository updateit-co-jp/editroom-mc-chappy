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
import java.util.Optional;
import java.util.Properties;

/**
 * Persists the Working projects selection each Codex thread was started with.
 * An empty list means "all open projects" (an unrestricted selection).
 */
final class ThreadProjectStore {
    private static final int MAX_ENTRIES = 2_000;
    private static final String TIMESTAMP_SEPARATOR = "|";

    private final Path file;
    private final Properties values = new Properties();
    private boolean loaded;

    ThreadProjectStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("Thread project store path must not be null");
        }
        this.file = file.toAbsolutePath().normalize();
    }

    synchronized Optional<List<String>> get(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return Optional.empty();
        }
        ensureLoaded();
        String raw = values.getProperty(threadId);
        if (raw == null) {
            return Optional.empty();
        }
        int separator = raw.indexOf(TIMESTAMP_SEPARATOR);
        return Optional.of(WorkspaceProjectScope.decode(separator < 0 ? raw : raw.substring(separator + 1)));
    }

    synchronized void put(String threadId, List<String> projectNames) {
        if (threadId == null || threadId.isBlank()) {
            return;
        }
        ensureLoaded();
        String encoded = WorkspaceProjectScope.encode(projectNames == null ? List.of() : projectNames);
        String previous = values.getProperty(threadId);
        if (previous != null && previous.endsWith(TIMESTAMP_SEPARATOR + encoded)) {
            return;
        }
        values.setProperty(threadId, System.currentTimeMillis() + TIMESTAMP_SEPARATOR + encoded);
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
            CodexPlugin.logError("Unable to read saved Codex thread projects", error);
            values.clear();
        }
    }

    private void prune() {
        if (values.size() <= MAX_ENTRIES) {
            return;
        }
        List<Entry> entries = new ArrayList<>();
        for (String threadId : values.stringPropertyNames()) {
            entries.add(new Entry(threadId, timestamp(values.getProperty(threadId))));
        }
        entries.sort(Comparator.comparingLong(Entry::timestamp));
        int removeCount = entries.size() - MAX_ENTRIES;
        for (int index = 0; index < removeCount; index++) {
            values.remove(entries.get(index).threadId());
        }
    }

    private static long timestamp(String raw) {
        int separator = raw == null ? -1 : raw.indexOf(TIMESTAMP_SEPARATOR);
        if (separator <= 0) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.substring(0, separator));
        } catch (NumberFormatException error) {
            return 0L;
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
                values.store(output, "EDITROOM-mc-chappy thread working projects");
            }
            try {
                Files.move(temporary, file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveFailure) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            CodexPlugin.logError("Unable to save Codex thread projects", error);
        }
    }

    private record Entry(String threadId, long timestamp) {
    }
}
