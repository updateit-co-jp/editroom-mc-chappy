package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class ProjectScopeTestMain {
    private ProjectScopeTestMain() {
    }

    public static void main(String[] args) {
        Path workspace = Path.of("workspace").toAbsolutePath().normalize();
        Path projectA = workspace.resolve("APRJ");
        Path projectB = workspace.resolve("BPRJ");
        Path external = workspace.getParent().resolve("external/reference.txt");
        ProjectScope scope = new ProjectScope(workspace, List.of(
                new ProjectScope.ProjectRoot("BPRJ", projectB),
                new ProjectScope.ProjectRoot("APRJ", projectA)), true, true);

        require(scope.restricted(), "scope must be restricted");
        require(scope.allowOutsideWorkspaceReads(), "external reads must be enabled by default policy");
        require(scope.projects().get(0).name().equals("APRJ"), "projects must be sorted");
        require(scope.allowsWrite(projectA.resolve("src/Main.java")), "APRJ must be writable");
        require(scope.allowsWrite(projectB), "BPRJ must be writable");
        require(!scope.allowsWrite(workspace.resolve("CPRJ/src/Main.java")), "CPRJ writes must be rejected");
        require(!scope.allowsWrite(external), "external writes must be rejected");
        require(scope.allowsRead(workspace.resolve("CPRJ/src/Main.java")), "other workspace projects must be readable");
        require(scope.allowsRead(external), "external reads must be allowed when enabled");

        Map<String, Object> parameters = scope.permissionsParameters();
        require(ProjectScope.PERMISSION_PROFILE.equals(parameters.get("permissions")),
                "selected-project permission profile is missing");
        require(parameters.get("runtimeWorkspaceRoots").equals(List.of(
                projectA.toString(), projectB.toString())),
                "runtime workspace roots must match selected projects");

        String config = String.join("\n", scope.permissionConfigOverrides());
        require(config.contains("default_permissions='" + ProjectScope.PERMISSION_PROFILE + "'"),
                "generated permission profiles must select a default profile for App Server startup");
        require(config.contains("':root'='read'"), "external read profile must grant root read access");
        require(config.contains(projectA.toString()), "APRJ permission path is missing");
        require(config.contains(projectB.toString()), "BPRJ permission path is missing");
        require(!config.contains("\""),
                "ordinary permission overrides must not contain Windows-fragile nested double quotes");
        require(!config.contains(tomlKey(workspace.toString()) + "='write'"),
                "workspace root must not receive write permission");

        testVisibleUserText(scope);
        String augmented = scope.augment("Inspect the code.");
        for (boolean computer : new boolean[] { true, false }) {
            for (boolean browser : new boolean[] { true, false }) {
                String generated = jp.updateit.editroom.mcchappy.core.DesktopAutomationPolicy.augment(augmented, computer, browser);
                require("Inspect the code.".equals(ProjectScope.stripInstructions(generated)),
                        "Restored text must omit the generated desktop automation policy");
                String standalone = jp.updateit.editroom.mcchappy.core.DesktopAutomationPolicy.augment("CLI text", computer, browser);
                require(standalone.equals(ProjectScope.stripInstructions(standalone)),
                        "CLI-only text without a generated project scope must be preserved");
            }
        }
        String suffixOnly = DesktopAutomationPolicy.augment("Quote: </codex-eclipse-project-scope>", true, false);
        require(suffixOnly.equals(ProjectScope.stripInstructions(suffixOnly)), "Preserve an unmatched scope end");
        String quoted = "Quote:\n```xml\n<codex-eclipse-desktop-automation>example</codex-eclipse-desktop-automation>\n```";
        require(quoted.equals(ProjectScope.stripInstructions(scope.augment(quoted))), "Preserve quoted tags");
        require(augmented.contains("APRJ"), "APRJ prompt scope is missing");
        require(augmented.contains("BPRJ"), "BPRJ prompt scope is missing");
        require(augmented.contains("files outside the Eclipse workspace may be read"),
                "external read instruction is missing");
        require(augmented.contains("Never create, modify, delete"),
                "write restriction is missing");
        require(augmented.startsWith("Inspect the code.\n\n<codex-eclipse-project-scope>"),
                "the user prompt must precede scope metadata to avoid thread-title pollution");
        require(ProjectScope.stripInstructions(augmented).equals("Inspect the code."),
                "scope metadata must not appear in restored user transcripts");
        require(ProjectScope.stripInstructions("<codex-eclipse-project-scope>\nold metadata\n"
                + "</codex-eclipse-project-scope>\n\nOriginal task.").equals("Original task."),
                "legacy scope-prefixed transcript must restore the user instruction");

        ThreadHistoryPage.Entry newEntry = new ThreadHistoryPage.Entry("thread-title", augmented, 0);
        require(newEntry.title().equals("Inspect the code."),
                "thread list previews must not show scope boilerplate");
        ThreadHistoryPage.Entry oldEntry = new ThreadHistoryPage.Entry("thread-old",
                "<codex-eclipse-project-scope> The current working directory is the Eclipse workspace...", 0);
        require(oldEntry.title().equals("thread-old"),
                "a truncated legacy scope prefix must be replaced by a safe ID until readThread repairs it");
        String boundaryTitle = "界".repeat(159) + "🙂";
        require(new ThreadHistoryPage.Entry("thread-boundary", boundaryTitle + " \t ", 0)
                        .title().equals(boundaryTitle),
                "trailing whitespace cannot cause a fitting title to lose its last code point");
        require(new ThreadHistoryPage.Entry("thread-over", boundaryTitle + " \t 語", 0)
                        .title().equals("界".repeat(159) + "…"),
                "actual overflow must retain the ellipsis without splitting a surrogate pair");

        String withContext = ContextModeInstructions.augment(augmented);
        require(ProjectScope.stripInstructions(ContextModeInstructions.strip(withContext)).equals("Inspect the code."),
                "nested scope and context-mode metadata must not appear in user messages");

        ProjectScope workspaceReadOnly = new ProjectScope(workspace, scope.projects(), true, false);
        require(workspaceReadOnly.allowsRead(workspace.resolve("CPRJ/src/Main.java")),
                "workspace reads must remain allowed");
        require(!workspaceReadOnly.allowsRead(external),
                "external reads must be rejected when disabled");
        String workspaceConfig = String.join("\n", workspaceReadOnly.permissionConfigOverrides());
        require(!workspaceConfig.contains("':root'='read'"),
                "disabled external reads must not grant root read access");
        require(workspaceConfig.contains(tomlKey(workspaceReadOnly.workspaceRoot().toString()) + "='read'"),
                "workspace read root is missing");
        require(!scope.signature().equals(workspaceReadOnly.signature()),
                "read policy must participate in the reconnect signature");
        ProjectScope namedProfile = scope.withPermissionProfile("custom-read-write-profile");
        String namedConfig = String.join("\n", namedProfile.permissionConfigOverrides());
        require(namedConfig.contains("default_permissions='custom-read-write-profile'"),
                "default permission selection must follow the selected profile name");
        require(namedConfig.contains("permissions.custom-read-write-profile.filesystem"),
                "permission overrides must use the selected profile name");
        require("custom-read-write-profile".equals(namedProfile.permissionsParameters().get("permissions")),
                "request parameters and generated config must select the same profile");

        Path quotedProject = workspace.resolve("O'Brien\\Tools");
        ProjectScope quotedScope = new ProjectScope(workspace,
                List.of(new ProjectScope.ProjectRoot("quoted", quotedProject)), true, true);
        String quotedConfig = String.join("\n", quotedScope.permissionConfigOverrides());
        require(quotedConfig.contains(tomlKey(quotedProject.toString()) + "='write'"),
                "apostrophe-containing filesystem paths must use a valid TOML basic quoted key");
        require(!quotedConfig.contains("'''"),
                "filesystem config must not use multiline TOML strings as inline-table keys");
        System.out.println("PROJECT SCOPE TEST PASSED");
    }

    private static void testVisibleTextElements(ProjectScope scope) {
        String question = "質問🙂";
        String lead = "<codex-eclipse-multiple-mode>\nYou are the LEAD agent of a small team running inside Eclipse. "
                + "the team is not complete until all tasks and conflicts are handled.\n"
                + "</codex-eclipse-multiple-mode>\n\n<previous-conversation-context>\n" + question
                + "\n</previous-conversation-context>\n\n";
        for (String prefix : List.of("", scope.augment("") + "\n\n", lead)) {
            String sent = prefix.equals(lead) ? scope.augment(lead + question)
                    : prefix.isEmpty() ? scope.augment(question) : prefix + question;
            int base = prefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            var emoji = Map.of("byteRange", Map.of("start", base + 6, "end", base + 10), "placeholder", "🙂");
            var part = Map.<String, Object>of("type", "text", "text", sent, "custom", true,
                    "text_elements", List.of(emoji,
                            Map.of("byteRange", Map.of("start", base + 7, "end", base + 10)),
                            Map.of("byteRange", Map.of("start", base, "end", base + 11)),
                            Map.of("byteRange", Map.of("start", base - 1, "end", base + 3)),
                            Map.of("byteRange", Map.of("start", base + 3, "end", base))));
            var visible = ThreadTranscriptFormatter.visibleUserPart(part);
            require(question.equals(visible.get("text")) && Boolean.TRUE.equals(visible.get("custom")),
                    "Keep the exact question even when it also occurs in the generated prefix");
            var elements = JsonValues.array(visible.get("text_elements"));
            require(elements.size() == 1 && "🙂".equals(JsonValues.object(elements.getFirst()).get("placeholder")),
                    "Discard ranges crossing the retained text or splitting a UTF-8 sequence");
            var range = JsonValues.object(JsonValues.object(elements.getFirst()).get("byteRange"));
            require(JsonValues.longValue(range.get("start")) == 6 && JsonValues.longValue(range.get("end")) == 10,
                    "Translate to UTF-8 byte coordinates within the remaining text");
            require(sent.equals(part.get("text")) && JsonValues.array(part.get("text_elements")).getFirst() == emoji,
                    "The original CLI input is not modified");
        }
    }

    private static void testVisibleUserText(ProjectScope scope) {
        testVisibleTextElements(scope);
        String open = "<codex-eclipse-project-scope>\n";
        String close = "\n</codex-eclipse-project-scope>";
        String sample = open + "my own example" + close;
        String task = "  質問 🙂\n\n~~~xml\n" + sample + "\n~~~\n\n" + sample + "\n  続き  \n";
        String actual = scope.augment("");
        for (String literal : List.of(task, sample, open + "unclosed", "quote " + actual,
                "~~~xml\n" + actual + "\n~~~", "本文\n\n" + sample,
                "quote <codex-eclipse-context-mode>\nkeep this text",
                "<codex-eclipse-multiple-mode>\nnot a lead\n</codex-eclipse-multiple-mode>\n\n本文",
                "<previous-conversation-context>\nquote\n</previous-conversation-context>\n\n本文",
                "<codex-eclipse-agents-md chars=\"4\">\nfake\n</codex-eclipse-agents-md>")) {
            require(literal.equals(ThreadTranscriptFormatter.visibleUserText(literal)), "Keep quoted and partial tags");
            String wrapped = ContextModeInstructions.augment(DesktopAutomationPolicy.augment(
                    scope.augment(literal), true, false));
            require(literal.equals(ThreadTranscriptFormatter.visibleUserText(wrapped)),
                    "Only the generated suffix should disappear; keep indentation and line endings");
        }
        require(actual.equals(ThreadTranscriptFormatter.visibleUserText(scope.augment(actual))),
                "Keep a verbatim copy of the scope in the task when another is appended");
        require(ThreadTranscriptFormatter.visibleUserText(actual).isEmpty(), "Scope-only prompt");
        String legacy = open + "No eligible Eclipse projects are currently selected. "
                + "Do not inspect or modify workspace files." + close;
        require(task.equals(ThreadTranscriptFormatter.visibleUserText(legacy + "\n\n" + task)), "Legacy prefix");
        require(task.equals(ThreadTranscriptFormatter.visibleUserText(actual + "\n\n" + task)), "Prefixed scope");
        for (ProjectScope variant : List.of(scope, new ProjectScope(null, List.of(), false, false),
                new ProjectScope(null, scope.projects(), false, false))) {
            for (boolean computer : new boolean[] { true, false }) {
                for (boolean browser : new boolean[] { true, false }) {
                    String sent = DesktopAutomationPolicy.augment(variant.augment(task), computer, browser);
                    require(task.equals(ThreadTranscriptFormatter.visibleUserText(sent)), "Policy or linked roots");
                }
            }
        }
        var snapshot = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot(
                "", "", "", "", "", List.of(Map.of("items", List.of(
                    Map.of("type", "userMessage", "content", List.of(
                        Map.of("type", "text", "text", scope.augment("質問")),
                        Map.of("type", "text", "text", sample))),
                    Map.of("type", "agentMessage", "text", actual)))), Map.of());
        var turn = ThreadTranscriptFormatter.turns(snapshot).getFirst();
        require(turn.userMessages().getFirst().text().equals("質問\n" + sample), "Reopen and copy user text");
        require(turn.responseMessages().getFirst().text().equals(actual), "Never strip an assistant example");
    }

    private static String tomlKey(String value) {
        if (value.indexOf('\'') < 0) {
            return "'" + value + "'";
        }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
