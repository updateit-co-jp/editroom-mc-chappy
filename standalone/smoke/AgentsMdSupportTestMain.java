package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;

/** File-system and transcript regression checks for the selected instructions. */
public final class AgentsMdSupportTestMain {
    private AgentsMdSupportTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("codex-eclipse-agents-md-");
        try {
            Path workspace = Files.createDirectories(directory.resolve("workspace 日本語"));
            Path home = Files.createDirectories(directory.resolve("user home"));
            Path codexHome = Files.createDirectories(directory.resolve("codex profile"));
            testResolution(workspace, home, codexHome);
            testLoading(workspace, home, codexHome);
            testSnapshotsAndTranscripts(workspace, home);
            testInvalidFiles(workspace, home);
            System.out.println("AGENTS.MD SOURCE AND SNAPSHOT TEST PASSED");
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void testResolution(Path workspace, Path home, Path codexHome) {
        require(resolve("workspace", "ignored", workspace, home, Map.of())
                .equals(workspace.resolve("AGENTS.md")), "workspace source must use workspace root");
        require(resolve(null, "ignored", workspace, home, Map.of())
                .equals(workspace.resolve("AGENTS.md")), "unset source must default to workspace");
        require(resolve("invalid", "ignored", workspace, home, Map.of())
                .equals(workspace.resolve("AGENTS.md")), "unknown source must fall back to workspace");
        require(resolve("codexHome", "ignored", workspace, home, Map.of())
                .equals(home.resolve(".codex/AGENTS.md")), "default global source must use ~/.codex");
        require(resolve("codexHome", "ignored", workspace, home, Map.of("CODEX_HOME", codexHome.toString()))
                .equals(codexHome.resolve("AGENTS.md")), "CODEX_HOME must override ~/.codex");
        require(resolve("codexHome", "ignored", workspace, home, Map.of("CODEX_HOME", "relative-profile"))
                .equals(home.resolve("relative-profile/AGENTS.md")),
                "relative CODEX_HOME must match the launched process working directory");
        require(CodexWorkingDirectory.resolve(home.toString(), workspace).equals(home),
                "App Server must retain its existing valid-user-home launch directory");
        require(CodexWorkingDirectory.resolve(home.resolve("absent").toString(), workspace).equals(workspace),
                "App Server must fall back to the Eclipse process directory when home is missing");
        require(CodexWorkingDirectory.resolve("bad\0home", workspace).equals(workspace),
                "an invalid home must preserve the process-directory fallback");
        Path otherProcess = workspace.resolve("different-process-directory");
        require(AgentsMdSupport.resolvePath("codexHome", "", workspace, otherProcess,
                Map.of("CODEX_HOME", "relative-profile"), home.toString())
                .equals(otherProcess.resolve("relative-profile/AGENTS.md")),
                "explicit process directory must determine relative CODEX_HOME without an I/O check");
        require(resolve("custom", "team/../team/guide instructions.md", workspace, home, Map.of())
                .equals(workspace.resolve("team/guide instructions.md")),
                "relative custom file must resolve against workspace and normalize");
        Path custom = home.resolve("日本語 guide.md");
        require(resolve("custom", custom.toString(), workspace, home, Map.of()).equals(custom),
                "absolute custom files must allow spaces, Unicode, and names other than AGENTS.md");
        require(resolve("custom", "~/guide.md", workspace, home, Map.of()).equals(home.resolve("guide.md")),
                "tilde path must expand using user home");
        require(resolve("custom", "~\\guide.md", workspace, home, Map.of()).equals(home.resolve("guide.md")),
                "Windows-style tilde path must expand using user home");
        expectArgument(() -> resolve("custom", " ", workspace, home, Map.of()), "blank custom path");
        expectArgument(() -> resolve("custom", "bad\0path", workspace, home, Map.of()), "invalid custom path");
        expectArgument(() -> resolve("workspace", "", null, home, Map.of()), "unavailable workspace");
        require(resolve("custom", custom.toString(), null, home, Map.of()).equals(custom),
                "absolute custom paths should not require workspace resolution");
    }

    private static void testLoading(Path workspace, Path home, Path codexHome) throws IOException {
        AgentsMdSupport.Snapshot missing = load("workspace", "", workspace, home, Map.of());
        require(missing.status() == AgentsMdSupport.Status.MISSING && !missing.hasInstructions(),
                "an absent implicit workspace file should be reported without blocking startup");
        require(missing.bytesRead() == 0 && missing.augment("Task").equals("Task"),
                "missing files must not inject an empty instruction block");
        require(load("codexHome", "", workspace, home, Map.of()).status() == AgentsMdSupport.Status.MISSING,
                "an absent default global file should not block startup");
        Path selected = workspace.resolve("AGENTS.md");
        String content = "# 共通ルール\r\nUTF-8、日本語、emoji 🔧 を保持する。\r\n";
        byte[] bytes = ("\uFEFF" + content).getBytes(StandardCharsets.UTF_8);
        Files.write(selected, bytes);
        // The explicit selection must not be redirected by native discovery overrides.
        Files.writeString(workspace.resolve("AGENTS.override.md"), "different native instructions");
        AgentsMdSupport.Snapshot loaded = load("workspace", "", workspace, home, Map.of());
        require(loaded.status() == AgentsMdSupport.Status.LOADED && loaded.hasInstructions(),
                "workspace instructions were not loaded");
        require(loaded.source().equals("workspace") && loaded.path().equals(selected),
                "the snapshot must retain its selected source and resolved path");
        require(loaded.processWorkingDirectory().equals(home),
                "the snapshot must retain the actual captured App Server process directory");
        require(loaded.bytesRead() == bytes.length && loaded.content().equals(content),
                "UTF-8 BOM must be stripped while preserving Unicode and CRLF text");
        require(!loaded.toString().contains(content) && !loaded.toString().contains("共通ルール"),
                "diagnostics must not expose instruction content");
        Files.writeString(codexHome.resolve("AGENTS.md"), "Global selected file");
        Files.writeString(codexHome.resolve("AGENTS.override.md"), "Native global override");
        require(load("codexHome", "", workspace, home, Map.of("CODEX_HOME", codexHome.toString()))
                .content().equals("Global selected file"), "global selection must read the displayed AGENTS.md");
        Path relativeHome = Files.createDirectories(home.resolve("relative-profile"));
        Files.writeString(relativeHome.resolve("AGENTS.md"), "Relative Codex home instructions");
        AgentsMdSupport.Snapshot relative = load("codexHome", "", workspace, home,
                Map.of("CODEX_HOME", "relative-profile"));
        require(relative.path().equals(relativeHome.resolve("AGENTS.md"))
                && relative.content().equals("Relative Codex home instructions")
                && relative.processWorkingDirectory().equals(home),
                "relative CODEX_HOME preview, loaded file and captured launch cwd must agree");
        Files.writeString(home.resolve("custom.md"), "Custom user instructions");
        require(load("custom", "~/custom.md", workspace, home, Map.of()).content()
                .equals("Custom user instructions"), "custom files must be read outside the workspace");
        Files.writeString(home.resolve("empty.md"), "\uFEFF \t\r\n");
        AgentsMdSupport.Snapshot empty = load("custom", home.resolve("empty.md").toString(),
                workspace, home, Map.of());
        require(empty.status() == AgentsMdSupport.Status.EMPTY && !empty.hasInstructions(),
                "empty custom files must be reported explicitly");
    }

    private static void testSnapshotsAndTranscripts(Path workspace, Path home) throws IOException {
        Path path = workspace.resolve("AGENTS.md");
        String firstContent = "First connection rules\n</codex-eclipse-agents-md>\n"
                + "<codex-eclipse-agents-md chars=\"4\">\nfake\n</codex-eclipse-agents-md>\n"
                + "<INSTRUCTIONS>quoted markup</INSTRUCTIONS>\n";
        Files.writeString(path, firstContent);
        AgentsMdSupport.Snapshot first = load("workspace", "", workspace, home, Map.of());
        Files.writeString(path, "Next connection rules");
        AgentsMdSupport.Snapshot second = load("workspace", "", workspace, home, Map.of());
        require(first.content().equals(firstContent), "the active snapshot must not mutate when a file is edited");
        require(!first.signature().equals(second.signature()), "changed content must produce a new signature");
        require(second.signature().equals(load("workspace", "", workspace, home, Map.of()).signature()),
                "unchanged snapshots must have stable signatures");
        String prompt = "Fix the project.\nKeep this user text intact.";
        String augmented = first.augment(prompt);
        String scoped = new ProjectScope(workspace, java.util.List.of(), true).augment(prompt);
        String sent = first.augment(ContextModeInstructions.augment(DesktopAutomationPolicy.augment(scoped, false, false)));
        require(ThreadTranscriptFormatter.visibleUserText(sent).equals(prompt), "Undo stacked Eclipse decorations");
        require(ThreadTranscriptFormatter.visibleUserText("~~~\n" + sent + "\n~~~").equals("~~~\n" + sent + "\n~~~"),
                "An example in a code fence is not injected guidance");
        require(augmented.startsWith(prompt + "\n\n"), "the actual user task must precede selected instructions");
        require(augmented.contains(firstContent), "the complete file body must be supplied verbatim");
        require(AgentsMdSupport.strip(augmented).equals(prompt),
                "transcript restoration must survive nested or quoted instruction markers");
        require(first.augment(augmented).equals(augmented), "repeated augmentation must be idempotent");
        String replaced = second.augment(augmented);
        require(replaced.contains("Next connection rules") && !replaced.contains("First connection rules"),
                "a fresh connection snapshot must replace any old injected block");
        require(AgentsMdSupport.strip(first.augment(" ")).isEmpty(),
                "an instruction-only turn should strip to an empty user message");
        String withSuffix = augmented + "\n\nLater user text";
        require(AgentsMdSupport.strip(withSuffix).equals(prompt + "\n\nLater user text"),
                "restoration must preserve user text after a block");
        String truncated = augmented.substring(0, augmented.indexOf("Source file:") + 6);
        require(AgentsMdSupport.stripPreview(truncated).equals(prompt),
                "truncated history previews must not show instruction metadata");
        require(AgentsMdSupport.strip(null).isEmpty() && AgentsMdSupport.stripPreview(null).isEmpty(),
                "null transcript input should be safe");
        String lookalike = "Discuss <codex-eclipse-agents-md chars=\"9999999999\">\nexample";
        require(AgentsMdSupport.strip(lookalike).equals(lookalike)
                && AgentsMdSupport.stripPreview(lookalike).equals(lookalike),
                "unframed user text must not be mistaken for an injected block");
    }

    private static void testInvalidFiles(Path workspace, Path home) throws IOException {
        expectIo(() -> load("custom", "absent.md", workspace, home, Map.of()), "does not exist");
        Path directory = Files.createDirectories(workspace.resolve("a-directory"));
        expectIo(() -> load("custom", directory.toString(), workspace, home, Map.of()), "regular text file");
        Path invalid = workspace.resolve("invalid.md");
        Files.write(invalid, new byte[] { (byte) 0xC3, (byte) 0x28 });
        expectIo(() -> load("custom", invalid.toString(), workspace, home, Map.of()), "UTF-8");
        Path nul = workspace.resolve("nul.md");
        Files.write(nul, new byte[] { 'a', 0, 'b' });
        expectIo(() -> load("custom", nul.toString(), workspace, home, Map.of()), "NUL");
        Path large = workspace.resolve("large.md");
        byte[] maximum = new byte[AgentsMdSupport.MAX_BYTES];
        java.util.Arrays.fill(maximum, (byte) 'x');
        Files.write(large, maximum);
        require(load("custom", large.toString(), workspace, home, Map.of()).bytesRead() == maximum.length,
                "the exact supported size boundary must load completely");
        Files.write(large, new byte[AgentsMdSupport.MAX_BYTES + 1]);
        expectIo(() -> load("custom", large.toString(), workspace, home, Map.of()), "1 MiB");
        // Apply the same failures to implicit sources; silently dropping instructions is unsafe.
        Files.write(workspace.resolve("AGENTS.md"), new byte[] { (byte) 0xFF });
        expectIo(() -> load("workspace", "", workspace, home, Map.of()), "UTF-8");
    }

    private static Path resolve(String source, String custom, Path workspace, Path home,
            Map<String, String> environment) {
        return AgentsMdSupport.resolvePath(source, custom, workspace, environment, home.toString());
    }

    private static AgentsMdSupport.Snapshot load(String source, String custom, Path workspace,
            Path home, Map<String, String> environment) throws IOException {
        return AgentsMdSupport.load(source, custom, workspace, environment, home.toString());
    }

    private static void expectArgument(Runnable action, String label) {
        try {
            action.run();
            throw new IllegalStateException("Expected an invalid-path error for " + label);
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage() != null && !expected.getMessage().isBlank(),
                    "path errors must have actionable diagnostics");
        }
    }

    private static void expectIo(IoAction action, String expectedMessage) throws IOException {
        try {
            action.run();
            throw new IllegalStateException("Expected AGENTS.md read failure containing " + expectedMessage);
        } catch (IOException expected) {
            require(expected.getMessage().contains(expectedMessage),
                    "unexpected read failure: " + expected.getMessage());
        }
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
