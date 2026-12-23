package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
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

    private final ThreadPropertyFile file;

    ThreadProjectStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("Thread project store path must not be null");
        }
        this.file = ThreadPropertyFile.open(file, "thread working projects");
    }

    Optional<List<String>> get(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return Optional.empty();
        }
        String raw = file.get(threadId);
        if (raw == null) {
            return Optional.empty();
        }
        int separator = raw.indexOf(TIMESTAMP_SEPARATOR);
        return Optional.of(WorkingProjectNames.decode(separator < 0 ? raw : raw.substring(separator + 1)));
    }

    void put(String threadId, List<String> projectNames) {
        if (threadId == null || threadId.isBlank()) {
            return;
        }
        String encoded = WorkingProjectNames.encode(projectNames);
        file.update(values -> {
            String previous = values.getProperty(threadId);
            if (previous != null && previous.endsWith(TIMESTAMP_SEPARATOR + encoded)) return false;
            values.setProperty(threadId, System.currentTimeMillis() + TIMESTAMP_SEPARATOR + encoded);
            prune(values);
            return true;
        });
    }

    private static void prune(Properties values) {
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

    private record Entry(String threadId, long timestamp) {
    }
}
