package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Properties;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/** One cached snapshot and writer per state file across all live views in this workbench. */
final class ThreadPropertyFile {
    private static final Map<Path, WeakReference<ThreadPropertyFile>> FILES = new WeakHashMap<>();
    private final Path file;
    private final String description;
    private Properties values;

    static synchronized ThreadPropertyFile open(Path path, String description) {
        Path key = path.toAbsolutePath().normalize();
        WeakReference<ThreadPropertyFile> ref = FILES.get(key);
        ThreadPropertyFile shared = ref == null ? null : ref.get();
        if (shared == null) {
            FILES.remove(key); // do not retain an equal key from a discarded instance
            shared = new ThreadPropertyFile(key, description);
            FILES.put(key, new WeakReference<>(shared));
        }
        return shared;
    }

    private ThreadPropertyFile(Path file, String description) {
        this.file = file;
        this.description = description;
    }

    synchronized String get(String threadId) {
        Properties current = load();
        return current == null ? null : current.getProperty(threadId);
    }

    /** Do not replace unreadable data, or expose an update in memory that we failed to save. */
    synchronized void update(Predicate<Properties> edit) {
        Properties current = load();
        if (current == null) return;
        Properties next = (Properties) current.clone();
        if (!edit.test(next)) return;
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), file.getFileName().toString() + ".", ".tmp");
            try {
                try (OutputStream out = Files.newOutputStream(temp)) {
                    next.store(out, "EDITROOM-mc-chappy " + description);
                }
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
                values = next;
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException error) {
            CodexPlugin.logError("Unable to save " + description, error);
        }
    }

    private Properties load() {
        if (values == null) {
            Properties loaded = new Properties();
            try (InputStream in = Files.newInputStream(file)) {
                loaded.load(in);
            } catch (NoSuchFileException missing) {
                // No record for a fresh workspace.
            } catch (IOException | IllegalArgumentException unreadable) {
                CodexPlugin.logError("Unable to load " + description, unreadable);
                return null;
            }
            values = loaded;
        }
        return values;
    }
}
