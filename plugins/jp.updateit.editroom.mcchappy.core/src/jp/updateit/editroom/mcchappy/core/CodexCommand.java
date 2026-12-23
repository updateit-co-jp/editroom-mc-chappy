package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Builds platform-correct command lines for the Codex App Server. */
public final class CodexCommand {
    private static final List<List<String>> APP_SERVER_TRANSPORT_ARGUMENTS = List.of(
            List.of(),
            List.of("--listen", "stdio://"),
            List.of("--stdio"));

    private CodexCommand() {
    }

    public static List<String> version(String executable) {
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("Codex executable is not configured");
        }
        String value = executable.trim();
        if (isWindows() && requiresCommandShell(value)) {
            if (value.indexOf('"') >= 0) {
                throw new IllegalArgumentException("Codex executable path must not contain a double quote");
            }
            return List.of("cmd.exe", "/d", "/s", "/c", "\"" + value + "\" --version");
        }
        return List.of(value, "--version");
    }

    public static List<String> standaloneAppServer(String executable) {
        return standaloneAppServer(executable, List.of());
    }

    public static List<String> standaloneAppServer(String executable, List<String> configOverrides) {
        return standaloneAppServerCommands(executable, configOverrides).get(0);
    }

    /**
     * Returns App Server launch forms in compatibility order. Stdio is the
     * official default transport, so the transport-free form is preferred.
     * Explicit --listen and legacy --stdio forms are retained as fallbacks for
     * pinned Codex versions and standalone binaries.
     */
    public static List<List<String>> standaloneAppServerCommands(
            String executable, List<String> configOverrides) {
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("Codex App Server executable is not configured");
        }
        if (configOverrides != null && !configOverrides.isEmpty()) {
            throw new IllegalArgumentException(
                    "Standalone codex-app-server cannot receive Codex CLI --config overrides");
        }
        String value = executable.trim();
        ArrayList<List<String>> commands = new ArrayList<>();
        for (List<String> transportArguments : APP_SERVER_TRANSPORT_ARGUMENTS) {
            commands.add(buildStandaloneCommand(value, transportArguments));
        }
        return List.copyOf(commands);
    }

    public static List<String> appServer(String executable) {
        return appServer(executable, List.of());
    }

    public static List<String> appServer(String executable, List<String> configOverrides) {
        return appServerCommands(executable, configOverrides).get(0);
    }

    public static List<List<String>> appServerCommands(String executable, List<String> configOverrides) {
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("Codex executable is not configured");
        }
        String value = executable.trim();
        List<String> overrides = configOverrides == null ? List.of() : List.copyOf(configOverrides);
        ArrayList<List<String>> commands = new ArrayList<>();
        for (List<String> transportArguments : APP_SERVER_TRANSPORT_ARGUMENTS) {
            commands.add(buildCliCommand(value, overrides, transportArguments));
        }
        return List.copyOf(commands);
    }

    private static List<String> buildStandaloneCommand(String executable, List<String> transportArguments) {
        if (isWindows() && requiresCommandShell(executable)) {
            if (executable.indexOf('"') >= 0) {
                throw new IllegalArgumentException("Codex App Server path must not contain a double quote");
            }
            StringBuilder commandLine = new StringBuilder("\"").append(executable).append("\"");
            appendShellArguments(commandLine, transportArguments);
            return List.of("cmd.exe", "/d", "/s", "/c", commandLine.toString());
        }
        ArrayList<String> command = new ArrayList<>();
        command.add(executable);
        command.addAll(transportArguments);
        return List.copyOf(command);
    }

    private static List<String> buildCliCommand(
            String executable, List<String> configOverrides, List<String> transportArguments) {
        if (isWindows() && requiresCommandShell(executable)) {
            if (executable.indexOf('"') >= 0) {
                throw new IllegalArgumentException("Codex executable path must not contain a double quote");
            }
            StringBuilder commandLine = new StringBuilder("\"").append(executable).append("\"");
            for (String override : configOverrides) {
                commandLine.append(" --config ").append(quoteConfigForWindowsShell(override));
            }
            commandLine.append(" app-server");
            appendShellArguments(commandLine, transportArguments);
            return List.of("cmd.exe", "/d", "/s", "/c", commandLine.toString());
        }
        ArrayList<String> command = new ArrayList<>();
        command.add(executable);
        boolean protectWindowsNativeArguments = isWindows() && usesLegacyWindowsProcessQuoting();
        for (String override : configOverrides) {
            command.add("--config");
            command.add(protectWindowsNativeArguments && override.indexOf('"') >= 0
                    ? quoteForWindowsNativeProcess(override)
                    : override);
        }
        command.add("app-server");
        command.addAll(transportArguments);
        return List.copyOf(command);
    }

    private static void appendShellArguments(StringBuilder commandLine, List<String> arguments) {
        for (String argument : arguments) {
            commandLine.append(' ').append(quoteForWindowsShell(argument));
        }
    }

    private static String quoteConfigForWindowsShell(String value) {
        String safe = value == null ? "" : value;
        if (safe.indexOf('"') >= 0) {
            throw new IllegalArgumentException(
                    "Codex config overrides containing a double quote cannot be passed safely through "
                            + "a Windows .cmd/.bat launcher. Configure the native codex.exe executable instead.");
        }
        return quoteForWindowsShell(safe);
    }

    private static String quoteForWindowsShell(String value) {
        String safe = value == null ? "" : value;
        if (!safe.matches(".*[\\s\"&|<>^()].*")) {
            return safe;
        }
        return "\"" + safe.replace("\"", "\\\"") + "\"";
    }

    /**
     * Pre-quotes one argument for the JDK's legacy Windows ProcessBuilder path.
     * The JDK otherwise leaves embedded quotes unescaped for native .exe files,
     * so the child process can receive a different argument than the Java list.
     */
    private static String quoteForWindowsNativeProcess(String value) {
        String safe = value == null ? "" : value;
        StringBuilder quoted = new StringBuilder(safe.length() + 8).append('"');
        int backslashes = 0;
        for (int index = 0; index < safe.length(); index++) {
            char character = safe.charAt(index);
            if (character == '\\') {
                backslashes++;
                continue;
            }
            if (character == '"') {
                quoted.append("\\".repeat(backslashes * 2 + 1)).append('"');
                backslashes = 0;
                continue;
            }
            quoted.append("\\".repeat(backslashes)).append(character);
            backslashes = 0;
        }
        quoted.append("\\".repeat(backslashes * 2)).append('"');
        return quoted.toString();
    }

    @SuppressWarnings("removal")
    private static boolean usesLegacyWindowsProcessQuoting() {
        String configured;
        try {
            configured = System.getProperty("jdk.lang.Process.allowAmbiguousCommands");
        } catch (SecurityException ignored) {
            return false;
        }
        if (configured != null) {
            return !"false".equalsIgnoreCase(configured);
        }
        return System.getSecurityManager() == null;
    }

    private static boolean requiresCommandShell(String executable) {
        String lower = executable.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".exe") || lower.endsWith(".com")) {
            return false;
        }
        return lower.endsWith(".cmd") || lower.endsWith(".bat") || !fileName(lower).contains(".");
    }

    private static String fileName(String value) {
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        return slash >= 0 ? value.substring(slash + 1) : value;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
