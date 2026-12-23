package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable Eclipse workspace/project scope passed to Codex turns and tools. */
public final class ProjectScope {
    public static final String PERMISSION_PROFILE = "codex-eclipse-projects";

    private static final String START = "<codex-eclipse-project-scope>";
    private static final String END = "</codex-eclipse-project-scope>";

    public record ProjectRoot(String name, Path path) {
        public ProjectRoot {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Project name is required");
            }
            Objects.requireNonNull(path, "path");
            name = name.trim();
            try {
                path = PathSecurity.canonicalizeForScope(path);
            } catch (java.io.IOException error) {
                throw new IllegalArgumentException("Project path cannot be canonicalized: " + path, error);
            }
        }
    }

    private final Path workspaceRoot;
    private final List<ProjectRoot> projects;
    private final List<ProjectRoot> readableProjects;
    private final boolean restricted;
    private final boolean allowOutsideWorkspaceReads;
    private final String permissionProfile;

    public ProjectScope(Path workspaceRoot, List<ProjectRoot> projects, boolean restricted) {
        this(workspaceRoot, projects, restricted, true);
    }

    public ProjectScope(
            Path workspaceRoot,
            List<ProjectRoot> projects,
            boolean restricted,
            boolean allowOutsideWorkspaceReads) {
        this(workspaceRoot, projects, restricted, allowOutsideWorkspaceReads, projects);
    }

    /**
     * Separates the writable Working Projects selection from every open Eclipse
     * project (including linked projects physically outside the workspace).
     */
    public ProjectScope(
            Path workspaceRoot, List<ProjectRoot> writableProjects, boolean restricted,
            boolean allowOutsideWorkspaceReads, List<ProjectRoot> readableProjects) {
        this(workspaceRoot, writableProjects, restricted, allowOutsideWorkspaceReads,
                readableProjects, PERMISSION_PROFILE);
    }

    private ProjectScope(
            Path workspaceRoot,
            List<ProjectRoot> projects,
            boolean restricted,
            boolean allowOutsideWorkspaceReads,
            List<ProjectRoot> readableProjects,
            String permissionProfile) {
        this.workspaceRoot = canonicalWorkspaceRoot(workspaceRoot);
        LinkedHashMap<String, ProjectRoot> unique = new LinkedHashMap<>();
        if (projects != null) {
            projects.stream()
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparing(ProjectRoot::name, String.CASE_INSENSITIVE_ORDER))
                    .forEach(project -> unique.putIfAbsent(project.name(), project));
        }
        this.projects = List.copyOf(unique.values());
        LinkedHashMap<String, ProjectRoot> readRoots = new LinkedHashMap<>();
        if (readableProjects != null) {
            readableProjects.stream().filter(Objects::nonNull)
                    .sorted(Comparator.comparing(ProjectRoot::name, String.CASE_INSENSITIVE_ORDER))
                    .forEach(project -> readRoots.putIfAbsent(project.name(), project));
        }
        // Every selected writable project must also be readable.
        for (ProjectRoot project : this.projects) {
            readRoots.putIfAbsent(project.name(), project);
        }
        this.readableProjects = List.copyOf(readRoots.values());
        this.restricted = restricted;
        this.allowOutsideWorkspaceReads = allowOutsideWorkspaceReads;
        if (permissionProfile == null || permissionProfile.isBlank()) {
            throw new IllegalArgumentException("Permission profile is required");
        }
        this.permissionProfile = permissionProfile.trim();
    }

    public Path workspaceRoot() {
        return workspaceRoot;
    }

    public List<ProjectRoot> projects() {
        return projects;
    }

    public List<ProjectRoot> readableProjects() {
        return readableProjects;
    }

    public boolean restricted() {
        return restricted;
    }

    public boolean allowOutsideWorkspaceReads() {
        return allowOutsideWorkspaceReads;
    }

    public String permissionProfile() {
        return permissionProfile;
    }

    public ProjectScope withPermissionProfile(String profile) {
        if (Objects.equals(permissionProfile, profile)) {
            return this;
        }
        return new ProjectScope(
                workspaceRoot, projects, restricted, allowOutsideWorkspaceReads, readableProjects, profile);
    }

    /**
     * Defines one static permission profile with separate read and write boundaries.
     * Selected Eclipse project roots are writable. The workspace is readable and,
     * when enabled in Preferences, the rest of the filesystem is also readable.
     */
    public List<String> permissionConfigOverrides() {
        StringBuilder filesystem = new StringBuilder(
                "permissions." + permissionProfile + ".filesystem={");
        Set<Path> mappedRoots = new HashSet<>();
        if (allowOutsideWorkspaceReads) {
            filesystem.append("':root'='read'");
        } else {
            filesystem.append("':minimal'='read'");
            if (workspaceRoot != null && !allowsWrite(workspaceRoot)) {
                filesystem.append(',')
                        .append(tomlCliString(workspaceRoot.toString()))
                        .append("='read'");
                mappedRoots.add(workspaceRoot);
            }
            for (ProjectRoot project : readableProjects) {
                // Project-specific writes supersede a read-only mapping. Avoid
                // a duplicate TOML key for a selected project.
                if (!allowsWrite(project.path()) && mappedRoots.add(project.path())
                        && (workspaceRoot == null || !PathSecurity.isWithin(workspaceRoot, project.path()))) {
                    filesystem.append(',')
                            .append(tomlCliString(project.path().toString()))
                            .append("='read'");
                }
            }
        }
        // Codex and common build tools need ephemeral scratch space. These entries
        // do not grant write access to arbitrary user files outside selected projects.
        filesystem.append(",':tmpdir'='write',':slash_tmp'='write'");
        mappedRoots.clear();
        for (ProjectRoot project : projects) {
            if (mappedRoots.add(project.path())) {
                filesystem.append(',')
                        .append(tomlCliString(project.path().toString()))
                        .append("='write'");
            }
        }
        filesystem.append('}');
        return List.of(
                "default_permissions=" + tomlCliString(permissionProfile),
                "permissions." + permissionProfile
                        + ".description='Read according to Eclipse preference; write only selected Eclipse projects'",
                filesystem.toString(),
                "permissions." + permissionProfile + ".network.enabled=false");
    }

    public List<Path> runtimeWorkspaceRoots() {
        return projects.stream().map(ProjectRoot::path).toList();
    }

    /**
     * Backward-compatible alias for the strict write boundary. Callers must opt in
     * explicitly to the broader read boundary via {@link #allowsRead(Path)}.
     */
    public boolean allows(Path candidate) {
        return allowsWrite(candidate);
    }

    public boolean allowsWrite(Path candidate) {
        if (candidate == null) {
            return false;
        }
        return projects.stream().anyMatch(project -> PathSecurity.isWithin(project.path(), candidate));
    }

    public boolean allowsRead(Path candidate) {
        if (candidate == null) {
            return false;
        }
        return allowOutsideWorkspaceReads || allowsWorkspaceRead(candidate);
    }

    /** Reads are always allowed for the workspace and every open Eclipse project. */
    public boolean allowsWorkspaceRead(Path candidate) {
        if (candidate == null) {
            return false;
        }
        return (workspaceRoot != null && PathSecurity.isWithin(workspaceRoot, candidate))
                || readableProjects.stream().anyMatch(project -> PathSecurity.isWithin(project.path(), candidate));
    }

    public boolean allowsAll(List<Path> candidates) {
        return allowsAllWrites(candidates);
    }

    public boolean allowsAllWrites(List<Path> candidates) {
        return candidates != null && candidates.stream().allMatch(this::allowsWrite);
    }

    public String signature() {
        StringBuilder value = new StringBuilder(restricted ? "restricted" : "all")
                .append('|').append(permissionProfile)
                .append("|externalRead=").append(allowOutsideWorkspaceReads);
        if (workspaceRoot != null) {
            value.append('|').append(workspaceRoot);
        }
        for (ProjectRoot project : projects) {
            value.append('|').append(project.name()).append('=').append(project.path());
        }
        for (ProjectRoot project : readableProjects) {
            value.append("|read:").append(project.name()).append('=').append(project.path());
        }
        return value.toString();
    }

    public String displayName() {
        if (!restricted) {
            return projects.isEmpty() ? "All open projects (none available)" : "All open projects";
        }
        if (projects.isEmpty()) {
            return "No projects selected";
        }
        if (projects.size() <= 3) {
            return String.join(", ", projects.stream().map(ProjectRoot::name).toList());
        }
        return String.join(", ", projects.subList(0, 3).stream().map(ProjectRoot::name).toList())
                + " +" + (projects.size() - 3);
    }

    public String augment(String prompt) {
        String original = prompt == null ? "" : prompt;
        StringBuilder instructions = new StringBuilder(START).append('\n');
        if (workspaceRoot != null) {
            instructions.append("The current working directory is the Eclipse workspace root: ")
                    .append(workspaceRoot).append('\n');
        }
        instructions.append("Read access: ");
        if (allowOutsideWorkspaceReads) {
            instructions.append("files outside the Eclipse workspace may be read when useful for the task. ")
                    .append("Use judgment and avoid unrelated or sensitive files.\n");
        } else {
            instructions.append("files inside the Eclipse workspace and all open Eclipse projects may be read, ")
                    .append("including linked projects outside the physical workspace. ")
                    .append("Do not search unrelated paths.\n");
        }
        instructions.append("For workspace file discovery, text search, and file content reads, ")
                .append("prefer the built-in eclipse_workspace tools (list_files, search_text, read_file). ")
                .append("They read files directly without PowerShell or a sandboxed shell, and never require ")
                .append("command execution approvals. On Windows prefer these tools over retrying ")
                .append("failed read-only PowerShell commands with elevated permissions.\n");
        instructions.append("To check a file's character encoding, use read_file (its header reports the detected ")
                .append("encoding) or the project's .settings/org.eclipse.core.resources.prefs.\n");
        instructions.append("To edit existing files, prefer eclipse_edit.edit_file: it keeps the file's encoding ")
                .append("(including MS932/Shift_JIS and EUC-JP), BOM and line endings. Always use it for files ")
                .append("that are not plain UTF-8, where apply_patch fails. Never convert a file's encoding ")
                .append("with shell commands or temporary copies. Use apply_patch to create new files.\n");
        for (ProjectRoot project : readableProjects) {
            if (workspaceRoot == null || !PathSecurity.isWithin(workspaceRoot, project.path())) {
                instructions.append("Open linked Eclipse project (readable): ")
                        .append(project.name()).append(" -> ").append(project.path()).append('\n');
            }
        }
        if (projects.isEmpty()) {
            instructions.append("Write access: no eligible Eclipse projects are selected. ")
                    .append("Do not create, modify, delete, move, rename, format, or build workspace files.\n");
        } else {
            instructions.append(restricted
                    ? "Write access is restricted to the following Eclipse projects:\n"
                    : "Write access is limited to the following open Eclipse projects:\n");
            for (ProjectRoot project : projects) {
                instructions.append("- ").append(project.name()).append(": ")
                        .append(project.path()).append('\n');
            }
            instructions.append("Never create, modify, delete, move, rename, format, or otherwise write files outside these project roots. ")
                    .append("Other workspace projects and all external user files are read-only.\n");
        }
        instructions.append(END);
        if (original.isBlank()) {
            return instructions.toString();
        }
        // Keep the actual user instruction first so Codex thread titles/previews
        // are derived from the user words rather than the scope boilerplate.
        return original + "\n\n" + instructions;
    }

    // The question can also occur verbatim in a generated prefix. Keep its
    // actual UTF-16 offset rather than searching for the stripped text later.
    record PromptSlice(String text, int start) { }

    /** Match one generated block at the edge, never arbitrary tags in user
     * prose. Existing titles use stripInstructions because they can be cut off. */
    static PromptSlice stripGeneratedScope(String message) {
        String scoped = DesktopAutomationPolicy.stripAfterScope(message, END);
        if (scoped.endsWith("\n" + END)) {
            int start = scoped.lastIndexOf(START + "\n");
            if ((start == 0 || start > 1 && scoped.startsWith("\n\n", start - 2))
                    && knownScope(scoped.substring(start + START.length() + 1, scoped.length() - END.length()))) {
                String prompt = start == 0 ? "" : scoped.substring(0, start - 2);
                int first = leadLength(prompt);
                return new PromptSlice(prompt.substring(first), first);
            }
        }
        // Early versions prepended the block instead of appending it.
        if (message.startsWith(START + "\n")) {
            int end = message.indexOf("\n" + END + "\n\n");
            if (end >= 0 && knownScope(message.substring(START.length() + 1, end + 1))) {
                int first = end + 1 + END.length() + 2;
                return new PromptSlice(message.substring(first), first);
            }
        }
        return new PromptSlice(message, 0);
    }

    private static boolean knownScope(String body) {
        var lines = body.lines().iterator();
        if (!lines.hasNext()) return false;
        String first = lines.next();
        if (first.startsWith("The current working directory is the Eclipse workspace root: ")) {
            if (!lines.hasNext()) return false;
            first = lines.next();
        }
        // Stored scopes can predate separate read/write rules.
        if (first.equals("No eligible Eclipse projects are currently selected. "
                + "Do not inspect or modify workspace files.")) return !lines.hasNext();
        if (first.equals("Only the following Eclipse projects are in scope for this task:")
                || first.equals("The following open Eclipse projects are in scope for this task:")) {
            return projectList(lines, "Do not list, search, read, traverse, or modify files outside these "
                    + "project roots. Workspace metadata and unlisted or closed projects are out of scope.");
        }
        if (!first.equals("Read access: files outside the Eclipse workspace may be read when useful for the task. "
                + "Use judgment and avoid unrelated or sensitive files.")
                && !first.equals("Read access: files inside the Eclipse workspace and all open Eclipse projects "
                        + "may be read, including linked projects outside the physical workspace. Do not search "
                        + "unrelated paths.")
                && !first.equals("Read access: files inside the Eclipse workspace and the selected writable "
                        + "projects may be read. Do not list, search, read, or traverse other paths outside "
                        + "the workspace.")) return false;
        while (lines.hasNext()) {
            String line = lines.next();
            if (line.equals("Write access: no eligible Eclipse projects are selected. "
                    + "Do not create, modify, delete, move, rename, format, or build workspace files.")) {
                return !lines.hasNext();
            }
            if (line.equals("Write access is restricted to the following Eclipse projects:")
                    || line.equals("Write access is limited to the following open Eclipse projects:")) {
                return projectList(lines, "Never create, modify, delete, move, rename, format, or otherwise "
                        + "write files outside these project roots. Other workspace projects and all external "
                        + "user files are read-only.");
            }
            if (!line.startsWith("For workspace file discovery, text search, and file content reads, ")
                    && !line.startsWith("For SVN revision investigations use svn log, cat, info, ")
                    && !line.startsWith("To check a file's character encoding, use read_file ")
                    && !line.startsWith("To edit existing files, prefer eclipse_edit.edit_file: ")
                    && !line.startsWith("Open linked Eclipse project (readable): ")) return false;
        }
        return false;
    }

    private static boolean projectList(Iterator<String> lines, String footer) {
        boolean project = false;
        while (lines.hasNext()) {
            String line = lines.next();
            if (line.equals(footer)) return project && !lines.hasNext();
            if (!line.startsWith("- ") || !line.contains(": ")) return false;
            project = true;
        }
        return false;
    }

    private static int leadLength(String text) {
        // Only a generated MULTIPLE lead can inject a preceding conversation.
        if (!text.startsWith("<codex-eclipse-multiple-mode>\nYou are the LEAD agent of a small team "
                + "running inside Eclipse. ")) return 0;
        String end = "the team is not complete until all tasks and conflicts are handled.\n"
                + "</codex-eclipse-multiple-mode>\n\n";
        int at = text.indexOf(end);
        if (at < 0) return 0;
        int first = at + end.length();
        if (text.startsWith("<previous-conversation-context>\n", first)) {
            String close = "\n</previous-conversation-context>\n\n";
            int last = text.indexOf(close, first);
            if (last >= 0) return last + close.length();
        }
        return first;
    }

    /** Removes our scoped instruction block from old and new persisted user messages. */
    public static String stripInstructions(String message) {
        String scoped = message != null && message.contains(START)
                ? DesktopAutomationPolicy.stripAfterScope(message, END) : message;
        String stripped = stripBlock(scoped, START, END);
        // MULTIPLE-mode lead instructions are plug-in generated, like the scope block.
        stripped = stripBlock(stripped, "<codex-eclipse-multiple-mode>", "</codex-eclipse-multiple-mode>");
        return stripBlock(stripped, "<previous-conversation-context>", "</previous-conversation-context>");
    }

    private static String stripBlock(String message, String open, String close) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        int start = message.indexOf(open);
        if (start < 0) {
            return message;
        }
        int end = message.indexOf(close, start + open.length());
        String before = message.substring(0, start).stripTrailing();
        if (end < 0) {
            return before;
        }
        String after = message.substring(end + close.length()).stripLeading();
        if (before.isBlank()) {
            return after;
        }
        return after.isBlank() ? before : before + "\n\n" + after;
    }

    public Map<String, Object> permissionsParameters() {
        ArrayList<String> roots = new ArrayList<>();
        for (Path root : runtimeWorkspaceRoots()) {
            roots.add(root.toString());
        }
        return Map.of(
                "permissions", permissionProfile,
                "runtimeWorkspaceRoots", List.copyOf(roots));
    }

    private static Path canonicalWorkspaceRoot(Path root) {
        if (root == null) {
            return null;
        }
        try {
            return PathSecurity.canonicalizeForScope(root);
        } catch (java.io.IOException error) {
            return root.toAbsolutePath().normalize();
        }
    }

    private static String tomlCliString(String value) {
        String safe = value == null ? "" : value;
        if (safe.indexOf('\n') >= 0 || safe.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("Codex config override values must be single-line");
        }

        // Windows ProcessBuilder reconstructs one native command line. With the
        // JDK's default legacy quoting, embedded double quotes can be consumed
        // before Codex receives the --config argument. Prefer a TOML literal
        // string so ordinary Windows paths contain no nested double quotes.
        boolean literalSafe = safe.indexOf('\'') < 0;
        for (int index = 0; literalSafe && index < safe.length(); index++) {
            char character = safe.charAt(index);
            literalSafe = character >= 0x20 && character != 0x7f;
        }
        if (literalSafe) {
            return "'" + safe + "'";
        }

        StringBuilder quoted = new StringBuilder(safe.length() + 2).append('"');
        for (int index = 0; index < safe.length(); index++) {
            char character = safe.charAt(index);
            switch (character) {
            case '"' -> quoted.append("\\\"");
            case '\\' -> quoted.append("\\\\");
            case '\b' -> quoted.append("\\b");
            case '\t' -> quoted.append("\\t");
            case '\f' -> quoted.append("\\f");
            default -> {
                if (character < 0x20 || character == 0x7f) {
                    quoted.append(String.format("\\u%04X", (int) character));
                } else {
                    quoted.append(character);
                }
            }
            }
        }
        return quoted.append('"').toString();
    }
}
