package jp.updateit.editroom.mcchappy.ui;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;

import jp.updateit.editroom.mcchappy.core.BunReleaseInstaller;
import jp.updateit.editroom.mcchappy.core.BunReleaseInstaller.InstalledRuntime;

/** Resolves the context-mode MCP launcher used by the Codex App Server. */
final class ContextModeRuntime {
    private static final String MANAGED_BUN_ROOT_PROPERTY = "codex.eclipse.bun.installRoot";

    record Configuration(List<String> codexConfigOverrides, String description) {
        Configuration {
            codexConfigOverrides = codexConfigOverrides == null ? List.of() : List.copyOf(codexConfigOverrides);
            description = description == null ? "context-mode" : description;
        }
    }

    static final class MissingRuntimeException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        MissingRuntimeException(String message) {
            super(message);
        }
    }

    private ContextModeRuntime() {
    }

    static Configuration resolve(IPreferenceStore store) {
        if (store == null || !store.getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED)) {
            return new Configuration(List.of(), "context-mode disabled");
        }
        String configured = store.getString(PreferenceConstants.CONTEXT_MODE_COMMAND);
        Path executable = resolveCommand(configured);
        if (executable != null && !isSupportedLauncher(executable)) {
            // Older preferences could accidentally retain the Codex executable in
            // the context-mode command field. Never treat an arbitrary executable
            // as an npx-compatible package runner because that would append
            // "--yes context-mode@..." to codex.exe and prevent App Server startup.
            executable = null;
        }
        if (isWindows() && executable != null && !isWindowsNativeLauncher(executable)) {
            // Do not inject a cmd.exe/npx command line into a Codex --config
            // override on Windows. Java must reconstruct a single native command
            // line for CreateProcess, and nested quotes in an MCP args array can
            // split --yes out as a top-level Codex CLI option. Prefer a native
            // context-mode.exe or bun.exe process instead.
            executable = null;
        }
        if (executable == null) {
            executable = resolveCommand("context-mode");
            if (isWindows() && executable != null && !isWindowsNativeLauncher(executable)) {
                executable = null;
            }
        }
        Launch launch;
        if (executable != null && isContextMode(executable)) {
            launch = new Launch(executable.toString(), List.of(), "global context-mode");
        } else {
            executable = resolvePackageRunner(executable);
            InstalledRuntime managedBun = null;
            if (executable == null) {
                managedBun = managedBunInstaller().findActiveInstalled().orElse(null);
                executable = managedBun == null ? null : managedBun.executable();
            }
            if (executable == null) {
                throw new MissingRuntimeException(
                        "context-mode is enabled, but neither a global context-mode command, npx, bunx, nor bun was found. "
                                + "EDITROOM-mc-chappy can download a private Bun runtime automatically.");
            }
            String version = store.getString(PreferenceConstants.CONTEXT_MODE_VERSION);
            if (version == null || version.isBlank()) {
                version = "latest";
            }
            String packageName = "context-mode@" + version.trim();
            launch = packageLaunch(executable, packageName, managedBun);
        }

        Path storage = CodexPlugin.requireDefault().getStateLocation()
                .append("context-mode")
                .toFile()
                .toPath()
                .toAbsolutePath()
                .normalize();
        List<String> overrides = configOverrides(launch, storage);
        return new Configuration(overrides, launch.description());
    }

    static InstalledRuntime installManagedBun(BunReleaseInstaller.Progress progress)
            throws IOException, InterruptedException {
        return managedBunInstaller().install(BunReleaseInstaller.DEFAULT_VERSION, progress);
    }

    static String detectCommand() {
        Path contextMode = resolveCommand("context-mode");
        if (contextMode != null) {
            return contextMode.toString();
        }
        if (isWindows()) {
            Path bun = resolveCommand("bun");
            if (bun != null && !isWindowsCommandScript(bun)) {
                return bun.toString();
            }
            return managedBunInstaller().findActiveInstalled()
                    .map(runtime -> runtime.executable().toString())
                    .orElse("");
        }
        Path npx = resolveCommand("npx");
        if (npx != null) {
            return npx.toString();
        }
        Path bunx = resolveCommand("bunx");
        if (bunx != null) {
            return bunx.toString();
        }
        Path bun = resolveCommand("bun");
        if (bun != null) {
            return bun.toString();
        }
        return managedBunInstaller().findActiveInstalled()
                .map(runtime -> runtime.executable().toString())
                .orElse("");
    }

    private static Path resolvePackageRunner(Path configured) {
        if (isWindows()) {
            if (configured != null && isBun(configured) && isWindowsNativeLauncher(configured)) {
                return configured;
            }
            Path bun = resolveCommand("bun");
            return bun != null && isWindowsNativeLauncher(bun) ? bun : null;
        }
        Path executable = configured;
        if (executable == null) {
            executable = resolveCommand("npx");
        }
        if (executable == null) {
            executable = resolveCommand("bunx");
        }
        if (executable == null) {
            executable = resolveCommand("bun");
        }
        return executable;
    }

    private static Launch packageLaunch(Path executable, String packageName, InstalledRuntime managedBun) {
        if (executable == null || !isSupportedPackageRunner(executable)) {
            throw new IllegalArgumentException(
                    "Unsupported context-mode package runner: " + executable
                            + ". Select context-mode, npx, bunx, or bun.");
        }

        if (isWindowsCommandScript(executable)) {
            String packageArguments;
            if (isNpx(executable)) {
                packageArguments = "--yes " + packageName;
            } else if (isBun(executable)) {
                packageArguments = "x " + packageName;
            } else {
                packageArguments = packageName;
            }
            String commandLine = quoteWindows(executable.toString()) + " " + packageArguments;
            return new Launch("cmd.exe", List.of("/d", "/s", "/c", commandLine),
                    executable.getFileName() + " " + packageName);
        }
        if (isBun(executable)) {
            String description = managedBun == null
                    ? executable.getFileName() + " x " + packageName
                    : "plugin-managed Bun " + managedBun.version() + " x " + packageName;
            return new Launch(executable.toString(), List.of("x", packageName), description);
        }
        if (isBunx(executable)) {
            return new Launch(executable.toString(), List.of(packageName),
                    executable.getFileName() + " " + packageName);
        }
        if (isNpx(executable)) {
            return new Launch(executable.toString(), List.of("--yes", packageName),
                    executable.getFileName() + " " + packageName);
        }
        throw new IllegalArgumentException("Unsupported context-mode package runner: " + executable);
    }

    private static List<String> configOverrides(Launch launch, Path storage) {
        // Use compact TOML literal strings. In particular, do not put nested
        // double quotes into Java ProcessBuilder arguments on Windows: the JVM
        // has to reconstruct one native command line, and nested quoting can
        // expose an MCP argument (such as --yes) to the Codex CLI parser.
        return List.of(
                "mcp_servers.context-mode.command=" + tomlCliString(launch.command()),
                "mcp_servers.context-mode.args=" + tomlCliArray(launch.args()),
                "mcp_servers.context-mode.env={CONTEXT_MODE_PLATFORM=" + tomlCliString("codex")
                        + ",CONTEXT_MODE_DIR=" + tomlCliString(storage.toString()) + "}",
                "mcp_servers.context-mode.startup_timeout_sec=120");
    }

    private static BunReleaseInstaller managedBunInstaller() {
        return new BunReleaseInstaller(managedBunInstallRoot(), CodexPlugin.pluginVersion());
    }

    private static Path managedBunInstallRoot() {
        String override = System.getProperty(MANAGED_BUN_ROOT_PROPERTY, "").trim();
        if (!override.isEmpty()) {
            try {
                return Path.of(override).toAbsolutePath().normalize();
            } catch (InvalidPathException error) {
                throw new IllegalStateException("Invalid managed Bun install root: " + override, error);
            }
        }
        return CodexPlugin.requireDefault().getStateLocation()
                .append("runtimes")
                .append("bun")
                .toFile()
                .toPath()
                .toAbsolutePath()
                .normalize();
    }

    private static Path resolveCommand(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        String value = configured.trim();
        if (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0) {
            try {
                Path direct = Path.of(value).toAbsolutePath().normalize();
                return executable(direct) ? direct : null;
            } catch (InvalidPathException ignored) {
                return null;
            }
        }
        for (Path candidate : candidates(value)) {
            if (executable(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static List<Path> candidates(String command) {
        Set<Path> result = new LinkedHashSet<>();
        String path = System.getenv("PATH");
        if (path != null) {
            for (String directory : path.split(File.pathSeparator)) {
                if (!directory.isBlank()) {
                    for (String name : commandNames(command)) {
                        try {
                            result.add(Path.of(directory, name));
                        } catch (InvalidPathException ignored) {
                            // Ignore malformed PATH entries.
                        }
                    }
                }
            }
        }
        String home = System.getProperty("user.home", "");
        if (!home.isBlank()) {
            Path root = Path.of(home);
            for (String name : commandNames(command)) {
                result.add(root.resolve(".local/bin").resolve(name));
                result.add(root.resolve(".npm-global/bin").resolve(name));
                result.add(root.resolve(".volta/bin").resolve(name));
                result.add(root.resolve(".bun/bin").resolve(name));
                result.add(root.resolve("Library/pnpm").resolve(name));
            }
            Path nvm = root.resolve(".nvm/versions/node");
            if (Files.isDirectory(nvm)) {
                try (var versions = Files.newDirectoryStream(nvm)) {
                    for (Path version : versions) {
                        for (String name : commandNames(command)) {
                            result.add(version.resolve("bin").resolve(name));
                        }
                    }
                } catch (Exception ignored) {
                    // Best-effort discovery only.
                }
            }
        }
        if ("macosx".equals(CodexExecutableResolver.normalizedOs())) {
            for (String name : commandNames(command)) {
                result.add(Path.of("/opt/homebrew/bin", name));
                result.add(Path.of("/usr/local/bin", name));
            }
        } else if ("linux".equals(CodexExecutableResolver.normalizedOs())) {
            for (String name : commandNames(command)) {
                result.add(Path.of("/usr/local/bin", name));
                result.add(Path.of("/usr/bin", name));
            }
        }
        return new ArrayList<>(result);
    }

    private static List<String> commandNames(String command) {
        if ("win32".equals(CodexExecutableResolver.normalizedOs())) {
            return List.of(command + ".exe", command + ".cmd", command + ".bat", command);
        }
        return List.of(command);
    }

    private static boolean executable(Path path) {
        return path != null && Files.isRegularFile(path)
                && ("win32".equals(CodexExecutableResolver.normalizedOs()) || Files.isExecutable(path));
    }

    private static boolean isSupportedLauncher(Path executable) {
        return isContextMode(executable) || isSupportedPackageRunner(executable);
    }

    private static boolean isSupportedPackageRunner(Path executable) {
        return isNpx(executable) || isBunx(executable) || isBun(executable);
    }

    private static boolean isContextMode(Path executable) {
        return "context-mode".equals(commandBaseName(executable));
    }

    private static boolean isNpx(Path executable) {
        return "npx".equals(commandBaseName(executable));
    }

    private static boolean isBun(Path executable) {
        return "bun".equals(commandBaseName(executable));
    }

    private static boolean isBunx(Path executable) {
        return "bunx".equals(commandBaseName(executable));
    }

    private static boolean isWindowsCommandScript(Path executable) {
        String name = fileName(executable);
        return name.endsWith(".cmd") || name.endsWith(".bat");
    }

    private static boolean isWindowsNativeLauncher(Path executable) {
        return executable != null
                && !isWindowsCommandScript(executable)
                && (isContextMode(executable) || isBun(executable));
    }

    private static boolean isWindows() {
        return "win32".equals(CodexExecutableResolver.normalizedOs());
    }

    private static String fileName(Path executable) {
        Path file = executable.getFileName();
        return file == null ? "" : file.toString().toLowerCase(Locale.ROOT);
    }

    private static String commandBaseName(Path executable) {
        String name = fileName(executable);
        for (String suffix : List.of(".exe", ".cmd", ".bat")) {
            if (name.endsWith(suffix)) {
                return name.substring(0, name.length() - suffix.length());
            }
        }
        return name;
    }

    private static String quoteWindows(String value) {
        return value.indexOf(' ') >= 0 ? "\"" + value.replace("\"", "\\\"") + "\"" : value;
    }

    static List<String> packageLaunchCommandForTest(Path executable, String packageName) {
        Launch launch = packageLaunch(executable, packageName, null);
        ArrayList<String> command = new ArrayList<>();
        command.add(launch.command());
        command.addAll(launch.args());
        return List.copyOf(command);
    }

    static boolean supportedLauncherForTest(Path executable) {
        return isSupportedLauncher(executable);
    }

    static boolean windowsNativeLauncherForTest(Path executable) {
        return isWindowsNativeLauncher(executable);
    }

    private static String tomlCliString(String value) {
        String safe = value == null ? "" : value;
        if (safe.indexOf('\n') >= 0 || safe.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("Codex config override values must be single-line");
        }
        if (safe.contains("'''")) {
            throw new IllegalArgumentException("Codex config override values must not contain three apostrophes");
        }
        return "'''" + safe + "'''";
    }

    private static String tomlCliArray(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        return values.stream().map(ContextModeRuntime::tomlCliString)
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
    }

    static List<String> configOverridesForTest(Path executable, String packageName, Path storage) {
        return configOverrides(packageLaunch(executable, packageName, null), storage);
    }

    private record Launch(String command, List<String> args, String description) {
    }
}
