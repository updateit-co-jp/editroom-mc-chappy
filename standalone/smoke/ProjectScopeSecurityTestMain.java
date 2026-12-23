package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class ProjectScopeSecurityTestMain {
    private ProjectScopeSecurityTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path workspace = Files.createTempDirectory("codex-scope-workspace-");
        Path project = Files.createDirectories(workspace.resolve("project"));
        Path otherProject = Files.createDirectories(workspace.resolve("other"));
        Path inside = Files.writeString(project.resolve("inside.txt"), "inside");
        Path otherInside = Files.writeString(otherProject.resolve("reference.txt"), "reference");
        Path outside = Files.createTempDirectory("codex-scope-outside-");
        Path outsideFile = Files.writeString(outside.resolve("outside.txt"), "outside");
        ProjectScope scope = new ProjectScope(workspace,
                List.of(new ProjectScope.ProjectRoot("project", project)), true, true);

        require(scope.allowsWrite(inside), "ordinary project file must be writable");
        require(scope.allowsWrite(project.resolve("new/sub/file.txt")),
                "non-existing descendants of a real project directory must be writable");
        require(!scope.allowsWrite(otherInside), "unselected workspace project must not be writable");
        require(!scope.allowsWrite(outsideFile), "outside file must not be writable");
        require(scope.allowsRead(otherInside), "other workspace project must be readable");
        require(scope.allowsRead(outsideFile), "external file must be readable when enabled");
        require(!scope.allowsWrite(project.resolve("..").resolve(outside.getFileName()).resolve("outside.txt")),
                "lexical parent write escape must be rejected");

        ProjectScope workspaceOnly = new ProjectScope(workspace, scope.projects(), true, false);
        require(workspaceOnly.allowsRead(otherInside), "workspace-only policy must read other projects");
        require(!workspaceOnly.allowsRead(outsideFile), "workspace-only policy must reject external reads");

        verifySymlinkEscape(scope, workspaceOnly, project, outside, outsideFile);
        System.out.println("PROJECT SCOPE CANONICAL PATH TEST PASSED");
    }

    private static void verifySymlinkEscape(
            ProjectScope externalReads,
            ProjectScope workspaceOnly,
            Path project,
            Path outside,
            Path outsideFile) throws IOException {
        Path link = project.resolve("outside-link");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | SecurityException | IOException unavailable) {
            System.out.println("PROJECT SCOPE SYMLINK TEST SKIPPED: " + unavailable.getClass().getSimpleName());
            return;
        }
        require(!externalReads.allowsWrite(link.resolve(outsideFile.getFileName())),
                "existing symlink write escape must be rejected");
        require(!externalReads.allowsWrite(link.resolve("new-file.txt")),
                "new file below an escaping symlink must be rejected for writes");
        require(externalReads.allowsRead(link.resolve(outsideFile.getFileName())),
                "external-read policy may follow a symlink for reads");
        require(!workspaceOnly.allowsRead(link.resolve(outsideFile.getFileName())),
                "workspace-only policy must reject a symlink read escape");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
