package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/** Validates that an Eclipse workspace resource still maps to the physical file being opened. */
final class WorkspaceFileOpenPolicy {
    private WorkspaceFileOpenPolicy() {
    }

    static boolean canOpenAsWorkspaceFile(boolean accessible, URI location, Path sourcePath) {
        if (!accessible || location == null || sourcePath == null
                || !"file".equalsIgnoreCase(location.getScheme())) {
            return false;
        }
        try {
            Path mappedPath = Path.of(location).toAbsolutePath().normalize();
            Path normalizedSource = sourcePath.toAbsolutePath().normalize();
            return Files.isRegularFile(mappedPath) && Files.isSameFile(mappedPath, normalizedSource);
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }
}
