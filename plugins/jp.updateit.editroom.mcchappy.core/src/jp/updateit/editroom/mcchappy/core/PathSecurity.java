package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/** Canonical path checks used by project-scope and Eclipse-tool boundaries. */
public final class PathSecurity {
    private PathSecurity() {
    }

    /**
     * Resolves existing path components through symbolic links. Missing trailing
     * components are appended to the nearest real existing ancestor. This keeps
     * checks useful for both existing files and files that are about to be created.
     */
    public static Path canonicalizeForScope(Path path) throws IOException {
        Path absolute = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        Deque<Path> missing = new ArrayDeque<>();
        Path existing = absolute;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            Path name = existing.getFileName();
            if (name != null) {
                missing.addFirst(name);
            }
            existing = existing.getParent();
        }
        if (existing == null) {
            throw new IOException("Path has no existing ancestor: " + absolute);
        }
        Path resolved = existing.toRealPath();
        for (Path component : missing) {
            resolved = resolved.resolve(component);
        }
        return resolved.normalize();
    }

    /** Returns true only when candidate resolves at or below root. */
    public static boolean isWithin(Path root, Path candidate) {
        if (root == null || candidate == null) {
            return false;
        }
        try {
            Path canonicalRoot = canonicalizeForScope(root);
            Path canonicalCandidate = canonicalizeForScope(candidate);
            return canonicalCandidate.startsWith(canonicalRoot);
        } catch (IOException | RuntimeException error) {
            return false;
        }
    }
}
