package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Files;
import java.nio.file.Path;

/** The App Server process directory, distinct from a thread's Eclipse workspace. */
public final class CodexWorkingDirectory {
    private CodexWorkingDirectory() {
    }

    /** Performs a directory metadata check; call off the SWT thread. */
    public static Path resolve() {
        return resolve(System.getProperty("user.home", ""), Path.of("."));
    }

    static Path resolve(String userHome, Path processDirectory) {
        String home = userHome == null ? "" : userHome.trim();
        if (!home.isEmpty()) {
            try {
                Path path = Path.of(home).toAbsolutePath().normalize();
                if (Files.isDirectory(path)) {
                    return path;
                }
            } catch (RuntimeException ignored) {
                // Match the existing App Server launch fallback for invalid homes.
            }
        }
        return processDirectory.toAbsolutePath().normalize();
    }
}
