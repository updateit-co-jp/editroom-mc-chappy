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
import java.util.Properties;

/**
 * Ledger of MULTIPLE worker/advisor threads that still have to be archived.
 *
 * <p>A thread is recorded as soon as its child run has a server thread ID and is
 * removed once {@code thread/archive} succeeded. Entries that survive an Eclipse
 * crash or a failed archive are swept on the next start. The History view also
 * uses the ledger to keep not-yet-archived sub-agent threads out of its lists.
 */
final class MultipleChildThreadStore {
    private static final int MAX_ENTRIES = 2_000;
    private static final String SEPARATOR = "|";

    private final Path file;
    private final Properties values = new Properties();
    private boolean loaded;

    MultipleChildThreadStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("Child thread store path must not be null");
        }
        this.file = file.toAbsolutePath().normalize();
    }

    synchronized void put(String childThreadId, String leadThreadId, String label) {
        if (childThreadId == null || childThreadId.isBlank()) {
            return;
        }
        ensureLoaded();
        if (values.containsKey(childThreadId)) {
            return;
        }
        values.setProperty(childThreadId, System.currentTimeMillis() + SEPARATOR
                + (leadThreadId == null ? "" : leadThreadId) + SEPARATOR
                + (label == null ? "" : label.replace('\n', ' ')));
        prune();
        save();
    }

    synchronized boolean contains(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return false;
        }
        ensureLoaded();
        return values.containsKey(threadId);
    }

    synchronized List<String> threadIds() {
        ensureLoaded();
        ArrayList<String> ids = new ArrayList<>(values.stringPropertyNames());
        ids.sort(Comparator.comparingLong(id -> timestamp(values.getProperty(id))));
        return ids;
    }

    synchronized void remove(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return;
        }
        ensureLoaded();
        if (values.remove(threadId) != null) {
            save();
        }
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
            CodexPlugin.logError("Unable to read the MULTIPLE child thread ledger", error);
            values.clear();
        }
    }

    private void prune() {
        if (values.size() <= MAX_ENTRIES) {
            return;
        }
        List<String> ids = new ArrayList<>(values.stringPropertyNames());
        ids.sort(Comparator.comparingLong(id -> timestamp(values.getProperty(id))));
        for (int index = 0; index < ids.size() - MAX_ENTRIES; index++) {
            values.remove(ids.get(index));
        }
    }

    private static long timestamp(String raw) {
        int separator = raw == null ? -1 : raw.indexOf(SEPARATOR);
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
                values.store(output, "EDITROOM-mc-chappy MULTIPLE child threads awaiting archive");
            }
            try {
                Files.move(temporary, file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveFailure) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            CodexPlugin.logError("Unable to save the MULTIPLE child thread ledger", error);
        }
    }
}
