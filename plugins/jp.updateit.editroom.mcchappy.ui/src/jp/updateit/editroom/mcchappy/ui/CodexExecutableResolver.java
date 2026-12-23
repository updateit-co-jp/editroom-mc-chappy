package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller;
import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller.InstalledRuntime;

/** Resolves the Codex CLI selected by the Eclipse preference mode. */
class CodexExecutableResolver {
    record Resolution(Path executable, boolean standaloneAppServer, String source, String version) {
        Resolution {
            if (executable == null) {
                throw new IllegalArgumentException("Codex executable must not be null");
            }
            executable = executable.toAbsolutePath().normalize();
            source = source == null || source.isBlank() ? "Codex runtime" : source;
            version = version == null || version.isBlank() ? null : version.trim();
        }

        Resolution(Path executable, boolean standaloneAppServer, String source) {
            this(executable, standaloneAppServer, source, null);
        }
    }

    Resolution resolve() throws CodexExecutableNotFoundException {
        ArrayList<String> attempts = new ArrayList<>();

        Resolution override = resolveConfigured(
                System.getProperty(PreferenceConstants.EXECUTABLE_SYSTEM_PROPERTY, "").trim(),
                "JVM system property",
                attempts);
        if (override != null) {
            return override;
        }

        String environment = System.getenv(PreferenceConstants.EXECUTABLE_ENVIRONMENT_VARIABLE);
        override = resolveConfigured(environment == null ? "" : environment.trim(),
                "environment variable",
                attempts);
        if (override != null) {
            return override;
        }

        if (isManagedMode()) {
            return resolveManaged(managedVersion(), attempts);
        }
        return resolveExisting(
                plugin().getPreferenceStore().getString(PreferenceConstants.EXECUTABLE),
                attempts);
    }

    boolean hasExecutableOverride() {
        String property = System.getProperty(PreferenceConstants.EXECUTABLE_SYSTEM_PROPERTY, "");
        if (property != null && !property.isBlank()) {
            return true;
        }
        String environment = System.getenv(PreferenceConstants.EXECUTABLE_ENVIRONMENT_VARIABLE);
        return environment != null && !environment.isBlank();
    }

    boolean isManagedMode() {
        String mode = plugin().getPreferenceStore().getString(PreferenceConstants.RUNTIME_MODE);
        return mode == null || mode.isBlank() || PreferenceConstants.RUNTIME_MODE_MANAGED.equals(mode);
    }

    String managedVersion() {
        String version = plugin().getPreferenceStore().getString(PreferenceConstants.MANAGED_VERSION);
        return version == null || version.isBlank() ? CodexReleaseInstaller.DEFAULT_VERSION : version.trim();
    }

    boolean usesLatestManagedVersion() {
        return isLatestVersion(managedVersion());
    }

    static boolean isLatestVersion(String version) {
        return version == null || version.isBlank() || "latest".equalsIgnoreCase(version.trim());
    }

    void rememberManagedVersion(String version) {
        if (version != null && !version.isBlank()) {
            plugin().getPreferenceStore().setValue(PreferenceConstants.MANAGED_VERSION, version.trim());
        }
    }

    Resolution resolutionFor(InstalledRuntime runtime) {
        return new Resolution(
                runtime.executable(),
                false,
                "plugin-managed Codex CLI " + runtime.version(),
                runtime.version());
    }

    Resolution resolveExistingForPreference(String configuredValue)
            throws CodexExecutableNotFoundException {
        return resolveExisting(configuredValue, new ArrayList<>());
    }

    Resolution resolveManagedForPreference(String version)
            throws CodexExecutableNotFoundException {
        return resolveManaged(version, new ArrayList<>());
    }


    InstalledRuntime installManaged(String version, CodexReleaseInstaller.Progress progress)
            throws IOException, InterruptedException {
        return managedInstaller().install(version, progress);
    }

    CodexReleaseInstaller managedInstaller() {
        Path root = plugin().getStateLocation()
                .append("managed-codex")
                .toFile()
                .toPath();
        return new CodexReleaseInstaller(root, CodexPlugin.pluginVersion());
    }

    private static CodexPlugin plugin() {
        return CodexPlugin.requireDefault();
    }

    private Resolution resolveExisting(String configuredValue, List<String> attempts)
            throws CodexExecutableNotFoundException {
        Resolution result = resolveConfigured(
                configuredValue == null ? "" : configuredValue.trim(),
                "Eclipse preference",
                attempts);
        if (result != null) {
            return result;
        }

        result = searchPathAndCommonLocations(attempts);
        if (result != null) {
            return result;
        }

        throw notFound(
                "No existing Codex CLI was found.",
                attempts,
                "Use Detect in Window > Preferences > MC-Chappy, specify an absolute path, "
                        + "or select Plugin-managed Codex CLI.");
    }

    private Resolution resolveManaged(String requestedVersion, List<String> attempts)
            throws CodexExecutableNotFoundException {
        String version = requestedVersion == null || requestedVersion.isBlank()
                ? CodexReleaseInstaller.DEFAULT_VERSION
                : requestedVersion.trim();
        CodexReleaseInstaller installer = managedInstaller();
        attempts.add("plugin-managed runtime " + version + " under " + installer.installRoot());
        return installer.findInstalled(version)
                .map(this::resolutionFor)
                .orElseThrow(() -> notFound(
                        "Plugin-managed Codex CLI " + version + " is not installed.",
                        attempts,
                        "It will be downloaded automatically the next time Connect, Send, or Account login is used. "
                                + "You can also download it from Window > Preferences > MC-Chappy."));
    }

    private Resolution resolveConfigured(String value, String source, List<String> attempts) {
        if (value == null || value.isBlank()) {
            return null;
        }

        if (!containsSeparator(value)) {
            Path fromPath = searchCommand(value, attempts);
            if (fromPath != null) {
                return new Resolution(fromPath, isStandaloneName(fromPath), source + " via PATH");
            }
        }

        try {
            Path direct = Path.of(value).toAbsolutePath().normalize();
            attempts.add(source + ": " + direct);
            if (isExecutable(direct)) {
                return new Resolution(direct, isStandaloneName(direct), source);
            }
        } catch (InvalidPathException error) {
            attempts.add(source + ": invalid path: " + value);
        }
        return null;
    }

    private static CodexExecutableNotFoundException notFound(
            String heading,
            List<String> attempts,
            String guidance) {
        String checked = attempts.isEmpty() ? "(none)" : String.join("\n- ", attempts);
        return new CodexExecutableNotFoundException(
                heading + "\n\n" + guidance + "\n\nChecked:\n- " + checked);
    }

    private Resolution searchPathAndCommonLocations(List<String> attempts) {
        Path path = searchCommand("codex", attempts);
        if (path != null) {
            return new Resolution(path, false, "PATH");
        }
        Path standalone = searchCommand("codex-app-server", attempts);
        if (standalone != null) {
            return new Resolution(standalone, true, "PATH");
        }

        Set<Path> candidates = new LinkedHashSet<>();
        String home = System.getProperty("user.home", "");
        if (!home.isBlank()) {
            Path homePath = Path.of(home);
            candidates.add(homePath.resolve(".local/bin/codex"));
            candidates.add(homePath.resolve(".cargo/bin/codex"));
            candidates.add(homePath.resolve(".volta/bin/codex"));
            candidates.add(homePath.resolve(".npm-global/bin/codex"));
            candidates.add(homePath.resolve(".bun/bin/codex"));
            candidates.add(homePath.resolve("Library/pnpm/codex"));
            addNvmCandidates(homePath, candidates, attempts);
        }
        if ("macosx".equals(normalizedOs())) {
            candidates.add(Path.of("/opt/homebrew/bin/codex"));
            candidates.add(Path.of("/usr/local/bin/codex"));
            candidates.add(Path.of("/opt/homebrew/bin/codex-app-server"));
            candidates.add(Path.of("/usr/local/bin/codex-app-server"));
        } else if ("linux".equals(normalizedOs())) {
            candidates.add(Path.of("/usr/local/bin/codex"));
            candidates.add(Path.of("/usr/bin/codex"));
        }

        for (Path candidate : candidates) {
            Path absolute = candidate.toAbsolutePath().normalize();
            attempts.add("common location: " + absolute);
            if (isExecutable(absolute)) {
                return new Resolution(absolute, isStandaloneName(absolute), "common installation location");
            }
        }
        return null;
    }

    private static void addNvmCandidates(Path home, Set<Path> candidates, List<String> attempts) {
        Path versions = home.resolve(".nvm/versions/node");
        if (!Files.isDirectory(versions)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(versions)) {
            for (Path version : stream) {
                candidates.add(version.resolve("bin/codex"));
            }
        } catch (IOException | SecurityException error) {
            attempts.add("unable to inspect nvm installations: " + error.getMessage());
        }
    }

    private Path searchCommand(String command, List<String> attempts) {
        String pathValue = System.getenv("PATH");
        if (pathValue == null || pathValue.isBlank()) {
            attempts.add("PATH is empty while searching for " + command);
            return null;
        }
        for (String directory : pathValue.split(java.io.File.pathSeparator)) {
            if (directory.isBlank()) {
                continue;
            }
            for (String name : commandNames(command)) {
                try {
                    Path candidate = Path.of(directory, name).toAbsolutePath().normalize();
                    attempts.add("PATH: " + candidate);
                    if (isExecutable(candidate)) {
                        return candidate;
                    }
                } catch (InvalidPathException error) {
                    attempts.add("PATH contains an invalid directory: " + directory);
                }
            }
        }
        return null;
    }

    private static List<String> commandNames(String command) {
        if (normalizedOs().equals("win32")) {
            return List.of(command + ".exe", command + ".cmd", command + ".bat", command);
        }
        return List.of(command);
    }

    private static boolean isExecutable(Path path) {
        return Files.isRegularFile(path) && (normalizedOs().equals("win32") || Files.isExecutable(path));
    }

    private static boolean containsSeparator(String value) {
        return value.indexOf('/') >= 0 || value.indexOf('\\') >= 0;
    }

    private static boolean isStandaloneName(Path path) {
        Path fileName = path.getFileName();
        return fileName != null
                && fileName.toString().toLowerCase(Locale.ROOT).contains("codex-app-server");
    }

    static String normalizedOs() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            return "macosx";
        }
        if (os.contains("win")) {
            return "win32";
        }
        if (os.contains("linux")) {
            return "linux";
        }
        return os.replaceAll("[^a-z0-9]+", "-");
    }
}
