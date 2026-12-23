package jp.updateit.editroom.mcchappy.ui;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WorkspaceFileOpenPolicyTestMain {
    private WorkspaceFileOpenPolicyTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("codex-workspace-file-open-");
        try {
            Path source = Files.writeString(directory.resolve("Source.java"), "class Source {}\n");
            Path other = Files.writeString(directory.resolve("Other.java"), "class Other {}\n");
            Path missing = directory.resolve("Missing.java");

            require(WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(true, source.toUri(), source),
                    "accessible workspace file with the same physical path must be accepted");
            require(WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(true,
                    directory.resolve(".").resolve(source.getFileName()).toUri(), source),
                    "normalized aliases of the same physical file must be accepted");
            require(!WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(false, source.toUri(), source),
                    "inaccessible workspace resources must be rejected");
            require(!WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(true, null, source),
                    "workspace resources without a location URI must be rejected");
            require(!WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(true,
                    URI.create("https://example.invalid/Source.java"), source),
                    "non-file workspace locations must be rejected");
            require(!WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(true, other.toUri(), source),
                    "a workspace resource mapped to a different file must be rejected");
            require(!WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(true, missing.toUri(), missing),
                    "missing physical files must be rejected");
        } finally {
            try (var paths = Files.walk(directory)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (java.io.IOException error) {
                        throw new RuntimeException(error);
                    }
                });
            }
        }
        System.out.println("WORKSPACE FILE OPEN POLICY TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
