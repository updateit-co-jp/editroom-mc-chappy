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
import java.util.Objects;
import java.util.Properties;

/**
 * Permanent ledger of MULTIPLE child turns, keyed by the lead thread.
 *
 * <p>Unlike {@link MultipleChildThreadStore}, entries are not removed on archive: the
 * "conversation only" view reads them to show each worker and advisor reply in place.
 * A null file keeps the ledger in memory only.
 */
final class MultipleTeamTranscriptStore {
    private static final int MAX_ENTRIES = 5_000;
    private static final String SEPARATOR = "|";
    private static final String KEY_SEPARATOR = "#";

    private final Path file;
    private final Properties values = new Properties();
    private boolean loaded;

    MultipleTeamTranscriptStore(Path file) {
        this.file = file == null ? null : file.toAbsolutePath().normalize();
    }

    synchronized void put(TeamTurnLink link) {
        Objects.requireNonNull(link, "link");
        ensureLoaded();
        String key = link.childThreadId() + KEY_SEPARATOR + link.childTurnId();
        if (values.containsKey(key)) {
            return;
        }
        values.setProperty(key, String.join(SEPARATOR,
                Long.toString(nextTimestamp()),
                link.leadThreadId(),
                link.leadTurnId(),
                link.childThreadId(),
                link.childTurnId(),
                link.advisor() ? "1" : "0",
                link.label()));
        prune();
        save();
    }

    /** Later than every stored link, since links added in one millisecond must keep their order too. */
    private long nextTimestamp() {
        long latest = 0L;
        for (String key : values.stringPropertyNames()) {
            latest = Math.max(latest, timestamp(values.getProperty(key)));
        }
        return Math.max(System.currentTimeMillis(), latest + 1);
    }

    /** Links of one lead thread, oldest first. */
    synchronized List<TeamTurnLink> linksFor(String leadThreadId) {
        if (leadThreadId == null || leadThreadId.isBlank()) {
            return List.of();
        }
        ensureLoaded();
        ArrayList<TeamTurnLink> links = new ArrayList<>();
        for (String key : values.stringPropertyNames()) {
            TeamTurnLink link = parse(values.getProperty(key));
            if (link != null && leadThreadId.equals(link.leadThreadId())) {
                links.add(link);
            }
        }
        links.sort(Comparator.comparingLong(link -> timestamp(values.getProperty(key(link)))));
        return List.copyOf(links);
    }

    private static String key(TeamTurnLink link) {
        return link.childThreadId() + KEY_SEPARATOR + link.childTurnId();
    }

    private static TeamTurnLink parse(String raw) {
        if (raw == null) {
            return null;
        }
        // The label is last and may contain the separator, so split only six times.
        String[] parts = raw.split("\\" + SEPARATOR, 7);
        if (parts.length < 6) {
            return null;
        }
        try {
            String label = parts.length == 7 ? parts[6] : "";
            return new TeamTurnLink(parts[1], parts[2], parts[3], parts[4], "1".equals(parts[5]), label);
        } catch (NullPointerException error) {
            return null;
        }
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try (InputStream input = Files.newInputStream(file)) {
            values.load(input);
        } catch (IOException | IllegalArgumentException error) {
            CodexPlugin.logError("Unable to read the MULTIPLE team transcript ledger", error);
            values.clear();
        }
    }

    private void prune() {
        if (values.size() <= MAX_ENTRIES) {
            return;
        }
        List<String> keys = new ArrayList<>(values.stringPropertyNames());
        keys.sort(Comparator.comparingLong(key -> timestamp(values.getProperty(key))));
        for (int index = 0; index < keys.size() - MAX_ENTRIES; index++) {
            values.remove(keys.get(index));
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
        if (file == null) {
            return;
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream output = Files.newOutputStream(temporary)) {
                values.store(output, "EDITROOM-mc-chappy MULTIPLE team transcript links");
            }
            try {
                Files.move(temporary, file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveFailure) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            CodexPlugin.logError("Unable to save the MULTIPLE team transcript ledger", error);
        }
    }
}
