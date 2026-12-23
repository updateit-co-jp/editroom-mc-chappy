package jp.updateit.editroom.mcchappy.core;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Regression checks for workspace reads and the narrow Windows rg approval. */
public final class WorkspaceReadSecurityTestMain {
    private WorkspaceReadSecurityTestMain() { }

    public static void main(String[] arguments) throws Exception {
        Path workspace = Files.createTempDirectory("eclipse-workspace-read-");
        Path selected = Files.createDirectories(workspace.resolve("com.example.app.ui"));
        Path another = Files.createDirectories(workspace.resolve("unselected-project"));
        Path linked = Files.createTempDirectory("eclipse-linked-project-");
        Path unrelated = Files.createTempDirectory("eclipse-unrelated-");
        Files.writeString(selected.resolve("AGENTS.md"), "safe workspace instruction");
        Files.writeString(selected.resolve("ExternalFileStore.java"), "class ExternalFileStore {}\n");
        Files.writeString(selected.resolve("ImportOrphan.java"), "import x; // orphan and storage\n");
        Files.writeString(another.resolve("StorageUtil.java"), "class StorageUtil {}\n");
        Files.writeString(linked.resolve("LinkedOnly.java"), "linked project content\n");
        Path outsideSecret = Files.writeString(unrelated.resolve("secret.txt"), "secret should not be read\n");
        Files.writeString(selected.resolve("ms932.java"), "class Ms932 { // 日本語の文字列 }\n",
                Charset.forName("windows-31j"));
        Files.write(selected.resolve("binary.dat"), new byte[] {1, 0, 2, 3});
        Files.write(selected.resolve("too-large.txt"), new byte[1024 * 1024 + 2]);

        ProjectScope scope = new ProjectScope(workspace,
                List.of(new ProjectScope.ProjectRoot("com.example.app.ui", selected)), true, false,
                List.of(new ProjectScope.ProjectRoot("com.example.app.ui", selected),
                        new ProjectScope.ProjectRoot("unselected-project", another),
                        new ProjectScope.ProjectRoot("linked-project", linked)));

        require(scope.allowsWorkspaceRead(another.resolve("StorageUtil.java")),
                "unselected workspace project must be readable");
        require(scope.allowsWorkspaceRead(linked.resolve("LinkedOnly.java")),
                "linked, unselected project must be readable");
        require(!scope.allowsWorkspaceRead(outsideSecret), "arbitrary outside file must not be readable");
        require(!scope.allowsWrite(another.resolve("StorageUtil.java")),
                "unselected workspace project must remain unwritable");
        require(!scope.allowsWrite(linked.resolve("LinkedOnly.java")),
                "linked project must remain unwritable");
        require(!scope.allowsRead(outsideSecret), "outside read preference must remain effective");
        require(scope.permissionConfigOverrides().stream()
                        .anyMatch(value -> value.contains(linked.toString()) && value.contains("='read'")),
                "linked project must be passed to Codex sandbox as readable");
        require(!scope.withPermissionProfile("other").allowsWrite(linked),
                "changing permission profile cannot grant new write roots");
        require(scope.signature().contains("read:linked-project="),
                "changes in open project read roots must affect scope signature");

        require(WorkspaceReadTools.definitions().size() == 1, "native tool namespace always registered");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) WorkspaceReadTools.definitions()
                .get(0).get("tools");
        require(tools.size() == 3, "list/search/read tools must be registered");
        for (Map<String, Object> tool : tools) {
            require(Map.of("x", 1).size() == 1 && tool.containsKey("inputSchema"),
                    "each native tool must declare a JSON input schema");
        }
        Map<String, Object> files = WorkspaceReadTools.execute(scope, "list_files",
                Map.of("path", "com.example.app.ui",
                        "globs", List.of("AGENTS.md", "*External*", "*FileStore*", "*Storage*", "*Import*", "*Orphan*")));
        require(success(files) && content(files).contains("AGENTS.md")
                && content(files).contains("ExternalFileStore.java")
                && content(files).contains("ImportOrphan.java"),
                "native list_files must implement sample rg --files glob behavior");
        require(success(WorkspaceReadTools.execute(scope, "list_files",
                        Map.of("path", "unselected-project"))),
                "unselected workspace project must be browsable");
        require(content(WorkspaceReadTools.execute(scope, "list_files",
                        Map.of("path", "linked-project"))).contains("LinkedOnly.java"),
                "linked project must be browseable by Eclipse project name");
        require(content(WorkspaceReadTools.execute(scope, "search_text",
                        Map.of("path", "com.example.app.ui", "query", "EXTERNAL", "ignoreCase", true)))
                        .contains("ExternalFileStore.java:1:"),
                "native source search must work independent of the shell");
        require(content(WorkspaceReadTools.execute(scope, "read_file",
                        Map.of("path", "com.example.app.ui/ms932.java"))).contains("日本語の文字列"),
                "native reader must support existing Japanese MS932 sources");
        require(content(WorkspaceReadTools.execute(scope, "read_file",
                        Map.of("path", "com.example.app.ui/AGENTS.md"))).contains("1: safe"),
                "native reader must return line-numbered file contents");
        require(!success(WorkspaceReadTools.execute(scope, "read_file",
                        Map.of("path", outsideSecret.toString()))),
                "native read must never follow external-read preference outside open projects");
        require(!success(WorkspaceReadTools.execute(scope, "read_file",
                        Map.of("path", "../" + unrelated.getFileName() + "/secret.txt"))),
                "native read must refuse lexical escapes");
        require(!success(WorkspaceReadTools.execute(scope, "read_file",
                        Map.of("path", "com.example.app.ui/binary.dat"))),
                "binary data must not be returned as text");
        require(!success(WorkspaceReadTools.execute(scope, "read_file",
                        Map.of("path", "com.example.app.ui/too-large.txt"))),
                "oversized file must not be returned or read without a size bound");
        require(!success(WorkspaceReadTools.execute(scope, "list_files",
                        Map.of("path", "com.example.app.ui", "globs", List.of("[")))),
                "invalid glob must return a controlled error");
        Path symlink = selected.resolve("external-link");
        try {
            Files.createSymbolicLink(symlink, unrelated);
            require(!success(WorkspaceReadTools.execute(scope, "read_file",
                    Map.of("path", "com.example.app.ui/external-link/secret.txt"))),
                    "native reads must refuse external symlink escapes");
            require(!content(WorkspaceReadTools.execute(scope, "list_files",
                    Map.of("path", "com.example.app.ui"))).contains("secret.txt"),
                    "directory walks must not traverse external symlink targets");
        } catch (UnsupportedOperationException | java.io.IOException unavailable) {
            // Symlinks may require extra privileges on some Windows test hosts.
        }

        String ps = "\"C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe\" -Command ";
        String rg = "rg --files -g AGENTS.md -g '*External*' -g '*FileStore*' -g '*Storage*' "
                + "-g '*Import*' -g '*Orphan*' com.example.app.ui";
        ServerRequest sample = approval(ps + "\"" + rg + "\"", workspace);
        require(Map.of("decision", "accept").equals(
                        WorkspaceReadCommandApprovals.automaticResponse(sample, scope)),
                "exact reported Windows sample should get one-shot read-only auto-approval");
        for (String read : List.of("svn log -v -r 1234 com.example.app.ui", "svn diff --internal-diff -c 1234 com.example.app.ui", "svn cat -r BASE com.example.app.ui/AGENTS.md", "svn info com.example.app.ui", "svn status com.example.app.ui", "svn list com.example.app.ui", "svn blame com.example.app.ui/AGENTS.md", "Get-Command svn, python, sqlite3 -ErrorAction SilentlyContinue | Select-Object Name,Source")) {
            require(WorkspaceReadCommandApprovals.automaticResponse(approval(ps + "\"" + read + "\"", workspace), scope) == null, "svn must use normal approval: " + read);
        }
        require(WorkspaceReadCommandApprovals.automaticResponse(
                approval(ps + "\"Get-Command python -ErrorAction SilentlyContinue | Select-Object Name,Source\"", workspace), scope) != null,
                "non-SVN tool discovery remains available");
        for (String unsafe : List.of("svn commit com.example.app.ui", "svn diff --diff-cmd evil com.example.app.ui", "svn log https://example.com/repo", "svn log ../" + unrelated.getFileName(), "svn log com.example.app.ui; exit 0", "Get-Command svn -ErrorAction SilentlyContinue | Invoke-Expression")) {
            require(WorkspaceReadCommandApprovals.automaticResponse(approval(ps + "\"" + unsafe + "\"", workspace), scope) == null, "unsafe read: " + unsafe);
        }
        ChangeHistoryExclusions exclusions = new ChangeHistoryExclusions(ChangeHistoryExclusions.DEFAULTS);
        for (String path : List.of("bin/A.class", "nested/bin/A.class", "nested/dist/bundle.js", ".svn/wc.db", "target/output")) {
            require(exclusions.excludes(selected.resolve(path), List.of(selected)), "default excluded: " + path);
            require(exclusions.absolutePatterns(List.of(selected)).stream().anyMatch(regex -> selected.resolve(path).toString().replace('\\', '/').matches(regex)), "persisted matcher: " + path);
        }
        require(!exclusions.excludes(selected.resolve("src/build/Main.java"), List.of(selected)), "nested source build remains visible");
        require(!new ChangeHistoryExclusions("").excludes(selected.resolve("bin/A.class"), List.of(selected)), "empty is respected");
        require(new ChangeHistoryExclusions("./**/bin/").excludes(selected.resolve("bin/A.class"), List.of(selected)), "zero-depth glob");
        String[] malicious = {
                "rg --files com.example.app.ui; Remove-Item secret.txt",
                "rg --files com.example.app.ui | Out-File pwned.txt",
                "rg --files com.example.app.ui >out.txt",
                "rg --files -g '*External*$(touch pwned)' com.example.app.ui",
                "rg --files -g '*External*'; Remove-Item -Recurse com.example.app.ui",
                "rg --files --pre powershell.exe com.example.app.ui",
                "rg --files ../" + unrelated.getFileName(),
                "rg --files /etc", "Get-Content com.example.app.ui/AGENTS.md",
                "rg -n foo com.example.app.ui", "rg --files com.example.app.ui; exit 0",
                "rg --files com.example.app.ui`nWrite-Output dangerous",
        };
        for (String shellCommand : malicious) {
            require(WorkspaceReadCommandApprovals.automaticResponse(
                            approval(ps + "\"" + shellCommand + "\"", workspace), scope) == null,
                    "must not autoapprove command: " + shellCommand);
        }
        require(WorkspaceReadCommandApprovals.automaticResponse(
                        approval(ps + "\"" + rg + "\"", unrelated), scope) == null,
                "external working directory must not be autoapproved");
        require(WorkspaceReadCommandApprovals.automaticResponse(
                        new ServerRequest(1, "item/commandExecution/requestApproval",
                                Map.of("command", ps + "\"" + rg + "\"", "cwd", workspace.toString(),
                                        "additionalPermissions", Map.of("fileSystem",
                                                Map.of("write", List.of(unrelated.toString()))))), scope) == null,
                "requests for extra permissions must not be autoapproved");
        require(WorkspaceReadCommandApprovals.automaticResponse(
                        new ServerRequest(1, "item/commandExecution/requestApproval",
                                Map.of("command", ps + "\"" + rg + "\"", "cwd", workspace.toString(),
                                        "commandActions", List.of(Map.of("type", "write")))), scope) == null,
                "explicitly writing commandActions must be refused");
        require(WorkspaceReadCommandApprovals.automaticResponse(
                        approval("powershell.exe -Command \"" + rg + "\"", workspace), scope) == null,
                "untrusted PowerShell executable on PATH must never bypass approval");
        require(WorkspaceReadCommandApprovals.automaticResponse(
                        approval(ps + "\"" + rg + "\"", workspace), null) == null,
                "missing scope must fail closed");

        System.out.println("WORKSPACE NATIVE READ / WINDOWS APPROVAL SECURITY TEST PASSED");
    }

    private static ServerRequest approval(String command, Path cwd) {
        return new ServerRequest(1, "item/commandExecution/requestApproval", Map.of(
                "command", command, "cwd", cwd.toString(),
                "commandActions", List.of(Map.of("type", "unknown", "command", command
                        .substring(command.indexOf(" -Command ") + 10).replaceAll("^\"|\"$", "")))));
    }

    private static boolean success(Map<String, Object> response) {
        return Boolean.TRUE.equals(response.get("success"));
    }

    private static String content(Map<String, Object> response) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) response.get("contentItems");
        return (String) items.get(0).get("text");
    }

    private static void require(boolean condition, String error) {
        if (!condition) {
            throw new AssertionError(error);
        }
    }
}
