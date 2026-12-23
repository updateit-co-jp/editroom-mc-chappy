package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Performs conservative maintenance of Codex's disposable SQLite diagnostic log store.
 * Conversation/state databases are deliberately never touched.
 */
public final class CodexDiskMaintenance {
    private static final String LOG_DB = "logs_2.sqlite";
    private static final long MODERN_CLEANUP_THRESHOLD = 128L * 1024L * 1024L;
    private static final String UPSTREAM_RECLAMATION_FROM_VERSION = "0.160.0";

    private CodexDiskMaintenance() {
    }

    public record Result(boolean performed, long reclaimedBytes, String message) {
        public Result {
            message = message == null ? "" : message;
        }
    }

    /**
     * Removes only {@code logs_2.sqlite*} while Codex is stopped.
     *
     * <p>Before 0.160.0 this is done whenever a diagnostic DB exists, because those
     * versions can retain very large TRACE log stores. From 0.160.0 onward Codex has
     * upstream background page reclamation, so this preflight only clears an inherited
     * store once it is already large. Unknown external versions use the same size guard.</p>
     */
    public static Result maintainBeforeLaunch(String codexVersion) {
        return maintainBeforeLaunch(codexVersion, logDatabaseCandidates(), isAnotherCodexProcessRunning());
    }

    static Result maintainBeforeLaunch(String codexVersion, List<Path> candidates, boolean anotherCodexRunning) {
        if (candidates == null || candidates.isEmpty()) {
            return new Result(false, 0, "No Codex diagnostic log database was found");
        }
        if (anotherCodexRunning) {
            return new Result(false, 0,
                    "Skipped Codex SQLite log maintenance because another Codex process is running");
        }

        boolean legacy = codexVersion != null && !codexVersion.isBlank()
                && !CodexReleaseInstaller.isVersionAtLeast(codexVersion, UPSTREAM_RECLAMATION_FROM_VERSION);
        long totalBytes = candidates.stream().mapToLong(CodexDiskMaintenance::databaseFamilySize).sum();
        if (!legacy && totalBytes < MODERN_CLEANUP_THRESHOLD) {
            return new Result(false, 0,
                    "Codex SQLite diagnostic logs are below the maintenance threshold");
        }

        long reclaimed = 0;
        int cleaned = 0;
        for (Path database : candidates) {
            long size = databaseFamilySize(database);
            try {
                deleteDatabaseFamily(database);
                reclaimed += size;
                cleaned++;
            } catch (IOException error) {
                return new Result(cleaned > 0, reclaimed,
                        "Codex SQLite log maintenance stopped at " + database + ": " + error.getMessage());
            }
        }
        return new Result(cleaned > 0, reclaimed,
                "Recreated " + cleaned + " Codex diagnostic log database(s); reclaimed approximately "
                        + humanBytes(reclaimed));
    }

    static List<Path> logDatabaseCandidates() {
        Set<Path> roots = new LinkedHashSet<>();
        String sqliteHome = System.getenv("CODEX_SQLITE_HOME");
        if (sqliteHome != null && !sqliteHome.isBlank()) {
            addPath(roots, sqliteHome);
        }
        String codexHome = System.getenv("CODEX_HOME");
        Path home;
        if (codexHome != null && !codexHome.isBlank()) {
            home = pathOrNull(codexHome);
        } else {
            String userHome = System.getProperty("user.home", "");
            home = userHome.isBlank() ? null : pathOrNull(Path.of(userHome, ".codex").toString());
        }
        if (home != null) {
            roots.add(home);
            roots.add(home.resolve("sqlite").toAbsolutePath().normalize());
        }

        ArrayList<Path> result = new ArrayList<>();
        for (Path root : roots) {
            Path db = root.resolve(LOG_DB).toAbsolutePath().normalize();
            if (Files.isRegularFile(db)
                    || Files.exists(Path.of(db + "-wal"))
                    || Files.exists(Path.of(db + "-shm"))) {
                result.add(db);
            }
        }
        return List.copyOf(result);
    }

    private static void addPath(Set<Path> roots, String value) {
        Path path = pathOrNull(value);
        if (path != null) {
            roots.add(path);
        }
    }

    private static Path pathOrNull(String value) {
        try {
            return Path.of(value).toAbsolutePath().normalize();
        } catch (RuntimeException error) {
            return null;
        }
    }

    static boolean isAnotherCodexProcessRunning() {
        try {
            return ProcessHandle.allProcesses().anyMatch(process -> {
                String command = process.info().command().orElse("");
                if (command.isBlank()) {
                    return false;
                }
                String fileName;
                try {
                    fileName = Path.of(command).getFileName().toString().toLowerCase(Locale.ROOT);
                } catch (RuntimeException error) {
                    fileName = command.toLowerCase(Locale.ROOT);
                }
                return fileName.equals("codex")
                        || fileName.equals("codex.exe")
                        || fileName.startsWith("codex-code-mode-host");
            });
        } catch (RuntimeException error) {
            // If process enumeration is unavailable, fail closed: do not touch SQLite files.
            return true;
        }
    }

    private static long databaseFamilySize(Path database) {
        long total = fileSize(database);
        total += fileSize(Path.of(database + "-wal"));
        total += fileSize(Path.of(database + "-shm"));
        return total;
    }

    private static long fileSize(Path path) {
        try {
            return Files.isRegularFile(path) ? Files.size(path) : 0;
        } catch (IOException error) {
            return 0;
        }
    }

    private static void deleteDatabaseFamily(Path database) throws IOException {
        Files.deleteIfExists(Path.of(database + "-shm"));
        Files.deleteIfExists(Path.of(database + "-wal"));
        Files.deleteIfExists(database);
    }

    private static String humanBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kib = bytes / 1024.0;
        if (kib < 1024) {
            return String.format(Locale.ROOT, "%.1f KiB", kib);
        }
        double mib = kib / 1024.0;
        if (mib < 1024) {
            return String.format(Locale.ROOT, "%.1f MiB", mib);
        }
        return String.format(Locale.ROOT, "%.2f GiB", mib / 1024.0);
    }
}
