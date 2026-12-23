package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class RuntimeInstallerTestMain {
    private RuntimeInstallerTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codex-runtime-installer-test-");
        try {
            verifyPlatformMappings();
            verifyAppServerLaunchForms();
            verifyPublishedAssetSelection();
            verifyLatestSelection(root);
            verifyModernLegacyRuntimeRequiresCodeModeHost(root);
            verifyPackageExtraction(root);
            verifyDirectBinaryExtraction(root);
            verifyTarExtraction(root);
            verifyZipExtraction(root);
            System.out.println("RUNTIME INSTALLER TEST PASSED");
        } finally {
            delete(root);
        }
    }

    private static void verifyPlatformMappings() {
        CodexReleaseInstaller.PlatformAsset mac = CodexReleaseInstaller.platformAsset("macosx", "aarch64");
        require("codex-aarch64-apple-darwin.tar.gz".equals(mac.assetName()), "macOS asset mismatch");
        CodexReleaseInstaller.PlatformAsset linux = CodexReleaseInstaller.platformAsset("linux", "x86_64");
        require("codex-x86_64-unknown-linux-musl.tar.gz".equals(linux.assetName()), "Linux asset mismatch");
        CodexReleaseInstaller.PlatformAsset windows = CodexReleaseInstaller.platformAsset("win32", "x86_64");
        require("codex-x86_64-pc-windows-msvc.exe.zip".equals(windows.assetName()),
                "Windows executable ZIP asset mismatch");
        CodexReleaseInstaller.PlatformAsset windowsPackage = CodexReleaseInstaller.packageAsset("win32", "x86_64");
        require("codex-package-x86_64-pc-windows-msvc.tar.gz".equals(windowsPackage.assetName()),
                "Windows package asset mismatch");
        require("bin/codex.exe".equals(windowsPackage.installedExecutableName()),
                "Windows package executable path mismatch");
        require("zip".equals(windows.archiveType()), "Windows primary asset must be the executable ZIP");
        require(CodexReleaseInstaller.platformAssets("win32", "x86_64").stream()
                .anyMatch(asset -> "codex-x86_64-pc-windows-msvc.zip".equals(asset.assetName())),
                "Legacy Windows ZIP fallback missing");
        require(CodexReleaseInstaller.platformAssets("win32", "x86_64").stream()
                .anyMatch(asset -> "codex-x86_64-pc-windows-msvc.exe.tar.gz".equals(asset.assetName())),
                "Legacy Windows tar.gz fallback missing");
    }

    private static void verifyAppServerLaunchForms() {
        String previousOs = System.getProperty("os.name");
        String previousAmbiguousCommands = System.getProperty("jdk.lang.Process.allowAmbiguousCommands");
        try {
            System.setProperty("os.name", "Windows 11");
            System.setProperty("jdk.lang.Process.allowAmbiguousCommands", "true");
            java.util.List<java.util.List<String>> commands = CodexCommand.appServerCommands(
                    "C:\\tools\\codex.exe", java.util.List.of());
            require(commands.size() == 3, "App Server launch compatibility forms are incomplete");
            require(commands.get(0).equals(java.util.List.of(
                    "C:\\tools\\codex.exe", "app-server")),
                    "Default stdio launch must not pass a transport flag");
            require(commands.get(1).equals(java.util.List.of(
                    "C:\\tools\\codex.exe", "app-server", "--listen", "stdio://")),
                    "--listen stdio fallback is missing");
            require(commands.get(2).equals(java.util.List.of(
                    "C:\\tools\\codex.exe", "app-server", "--stdio")),
                    "legacy --stdio fallback is missing");

            String override = "permissions.test.filesystem={\"C:\\\\Users\\\\O'Brien\"='write'}";
            java.util.List<String> quotedCommand = CodexCommand.appServerCommands(
                    "C:\\tools\\codex.exe", java.util.List.of(override)).get(0);
            String transported = quotedCommand.get(2);
            require(transported.startsWith("\"") && transported.endsWith("\""),
                    "Windows native config argument must be explicitly protected");
            require(override.equals(parseWindowsNativeArgument(transported)),
                    "Windows native argument quoting must preserve the exact TOML override");

            try {
                CodexCommand.appServerCommands("C:\\tools\\codex.cmd", java.util.List.of(override));
                throw new AssertionError("Windows command scripts must fail closed for nested double quotes");
            } catch (IllegalArgumentException expected) {
                require(expected.getMessage().contains("native codex.exe"),
                        "Windows command-script failure must explain the safe launcher requirement");
            }
        } finally {
            if (previousOs == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", previousOs);
            }
            if (previousAmbiguousCommands == null) {
                System.clearProperty("jdk.lang.Process.allowAmbiguousCommands");
            } else {
                System.setProperty("jdk.lang.Process.allowAmbiguousCommands", previousAmbiguousCommands);
            }
        }
    }

    private static String parseWindowsNativeArgument(String commandLineArgument) {
        require(commandLineArgument.length() >= 2
                        && commandLineArgument.charAt(0) == '"'
                        && commandLineArgument.charAt(commandLineArgument.length() - 1) == '"',
                "test argument must use outer quotes");
        StringBuilder parsed = new StringBuilder(commandLineArgument.length());
        boolean quoted = false;
        int index = 0;
        while (index < commandLineArgument.length()) {
            int backslashes = 0;
            while (index < commandLineArgument.length()
                    && commandLineArgument.charAt(index) == '\\') {
                backslashes++;
                index++;
            }
            if (index < commandLineArgument.length()
                    && commandLineArgument.charAt(index) == '"') {
                parsed.append("\\".repeat(backslashes / 2));
                if (backslashes % 2 == 0) {
                    quoted = !quoted;
                } else {
                    parsed.append('"');
                }
                index++;
                continue;
            }
            parsed.append("\\".repeat(backslashes));
            if (index < commandLineArgument.length()) {
                parsed.append(commandLineArgument.charAt(index++));
            }
        }
        require(!quoted, "test argument quotes must be balanced");
        return parsed.toString();
    }

    private static void verifyPublishedAssetSelection() {
        CodexReleaseInstaller.PlatformAsset current = CodexReleaseInstaller.selectPublishedAsset(
                "0.160.0",
                "win32",
                "x86_64",
                java.util.List.of(
                        "codex-x86_64-pc-windows-msvc.exe.zip",
                        "codex-package-x86_64-pc-windows-msvc.tar.gz"))
                .orElseThrow();
        require("package.tar.gz".equals(current.archiveType()),
                "0.144.0+ must select the canonical package with code-mode host");

        require(CodexReleaseInstaller.selectPublishedAsset(
                "0.160.0",
                "win32",
                "x86_64",
                java.util.List.of("codex-x86_64-pc-windows-msvc.exe.zip")).isEmpty(),
                "0.144.0+ must not fall back to an incomplete single executable asset");

        CodexReleaseInstaller.PlatformAsset old = CodexReleaseInstaller.selectPublishedAsset(
                "0.143.0",
                "win32",
                "x86_64",
                java.util.List.of(
                        "codex-x86_64-pc-windows-msvc.exe.zip",
                        "codex-package-x86_64-pc-windows-msvc.tar.gz"))
                .orElseThrow();
        require("zip".equals(old.archiveType()),
                "pre-0.144 releases must preserve the legacy single-binary preference");

        CodexReleaseInstaller.PlatformAsset legacy = CodexReleaseInstaller.selectPublishedAsset(
                "0.143.0",
                "win32",
                "x86_64",
                java.util.List.of("codex-x86_64-pc-windows-msvc.zip"))
                .orElseThrow();
        require("zip".equals(legacy.archiveType()), "Legacy Windows release must select ZIP fallback");

        require(!CodexReleaseInstaller.isVersionAtLeast("0.143.9", "0.144.0"),
                "0.143.x must remain below the code-mode host boundary");
        require(CodexReleaseInstaller.isVersionAtLeast("0.144.0", "0.144.0"),
                "0.144.0 must activate the canonical-package boundary");
    }

    private static void verifyLatestSelection(Path root) throws Exception {
        require("latest".equals(CodexReleaseInstaller.DEFAULT_VERSION),
                "Managed Codex default version must be latest");
        Path installRoot = root.resolve("managed-latest");
        CodexReleaseInstaller.PlatformAsset platform = CodexReleaseInstaller.currentPlatformAsset();
        createInstalledRuntime(installRoot, "0.142.0", platform.installedExecutableName());
        createInstalledRuntime(installRoot, "0.143.0", platform.installedExecutableName());

        Path previews = root.resolve("managed-previews");
        createInstalledRuntime(previews, "0.143.0-alpha.2", platform.installedExecutableName());
        createInstalledRuntime(previews, "0.143.0-alpha.10", platform.installedExecutableName());
        CodexReleaseInstaller previewInstaller = new CodexReleaseInstaller(previews, "test");
        require("0.143.0-alpha.10".equals(previewInstaller.findActiveInstalled().orElseThrow().version()),
                "Compare numeric prerelease identifiers numerically");
        createInstalledRuntime(previews, "0.143.0", platform.installedExecutableName());
        require("0.143.0".equals(previewInstaller.findActiveInstalled().orElseThrow().version()),
                "Prefer a final release to a prerelease at the same version");
        require(previewInstaller.findInstalled("0.143.0-alpha.2").isPresent(),
                "An explicitly selected preview must remain available");

        CodexReleaseInstaller installer = new CodexReleaseInstaller(installRoot, "test");
        require("0.143.0".equals(installer.findInstalled("latest").orElseThrow().version()),
                "latest must fall back to the newest installed runtime when no active marker exists");

        // A newer, incomplete managed package must not hide the older usable runtime.
        createInstalledRuntime(installRoot, "0.150.0", platform.installedExecutableName());
        require(installer.findInstalled("0.150.0").isEmpty(), "A pinned incomplete runtime must not fall back");
        require("0.143.0".equals(installer.findActiveInstalled().orElseThrow().version()),
                "The latest usable Codex should be selected when a newer package lacks its host");
        Files.writeString(installRoot.resolve("active.json"), "{\"version\":\"latest\"}");
        require("0.143.0".equals(installer.findInstalled("latest").orElseThrow().version()),
                "A non-concrete active marker must defer to the newest usable runtime");

        Files.writeString(installRoot.resolve("active.json"),
                "{\"version\":\"0.142.0\"}" + System.lineSeparator(),
                StandardCharsets.UTF_8);
        require("0.142.0".equals(installer.findInstalled("latest").orElseThrow().version()),
                "latest must resolve the active installed runtime");

        installer.remove("0.142.0");
        require("0.143.0".equals(installer.findActiveInstalled().orElseThrow().version()),
                "removing the active version must repair active.json to a remaining runtime");
        installer.remove("0.143.0");
        require(installer.findActiveInstalled().isEmpty(),
                "removing the final runtime must leave no active installation");
        require(!Files.exists(installRoot.resolve("active.json")),
                "removing the final runtime must remove the stale active marker");
    }

    private static void verifyModernLegacyRuntimeRequiresCodeModeHost(Path root) throws Exception {
        Path installRoot = root.resolve("managed-modern-incomplete");
        CodexReleaseInstaller.PlatformAsset platform = CodexReleaseInstaller.currentPlatformAsset();
        createInstalledRuntime(installRoot, "0.148.0", platform.installedExecutableName());
        Files.writeString(installRoot.resolve("0.148.0/metadata.json"),
                "{\"version\":\"0.148.0\",\"asset\":\"" + platform.assetName() + "\"}"
                        + System.lineSeparator(),
                StandardCharsets.UTF_8);
        CodexReleaseInstaller installer = new CodexReleaseInstaller(installRoot, "test");
        require(installer.findInstalled("0.148.0").isEmpty(),
                "0.148.0 single-binary install without codex-code-mode-host must be treated as incomplete");

        Path executable = installRoot.resolve("0.148.0").resolve(platform.installedExecutableName());
        Path host = executable.resolveSibling(
                System.getProperty("os.name", "").toLowerCase().contains("win")
                        ? "codex-code-mode-host.exe"
                        : "codex-code-mode-host");
        Files.writeString(host, "mock-host", StandardCharsets.UTF_8);
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            require(host.toFile().setExecutable(true, true) || Files.isExecutable(host),
                    "Test code-mode host executable permission could not be set");
        }
        require(installer.findInstalled("0.148.0").isPresent(),
                "Modern legacy layout with the required sibling host must remain usable");
    }

    private static void verifyPackageExtraction(Path root) throws Exception {
        Path archive = root.resolve("codex-package.tar.gz");
        try (OutputStream raw = Files.newOutputStream(archive);
                GZIPOutputStream gzip = new GZIPOutputStream(raw)) {
            writeTarEntry(gzip, "codex-package.json", "{}".getBytes(StandardCharsets.UTF_8), 0644);
            writeTarEntry(gzip, "bin/codex", "mock-codex".getBytes(StandardCharsets.UTF_8), 0755);
            writeTarEntry(gzip, "bin/codex-code-mode-host", "mock-host".getBytes(StandardCharsets.UTF_8), 0755);
            writeTarEntry(gzip, "codex-path/rg", "mock-rg".getBytes(StandardCharsets.UTF_8), 0755);
            gzip.write(new byte[1024]);
        }
        Path output = root.resolve("package-output");
        Files.createDirectories(output);
        CodexReleaseInstaller.extractArchive(
                archive, output, CodexReleaseInstaller.packageAsset("linux", "x86_64"));
        require(Files.isRegularFile(output.resolve("bin/codex")), "Package codex executable missing");
        require(Files.isRegularFile(output.resolve("bin/codex-code-mode-host")),
                "Package code-mode host missing");
        require(Files.isRegularFile(output.resolve("codex-path/rg")), "Package ripgrep helper missing");
    }

    private static void createInstalledRuntime(Path installRoot, String version, String executableName)
            throws IOException {
        Path executable = installRoot.resolve(version).resolve(executableName);
        Files.createDirectories(executable.getParent());
        Files.writeString(executable, "mock-codex", StandardCharsets.UTF_8);
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            require(executable.toFile().setExecutable(true, true) || Files.isExecutable(executable),
                    "Test runtime executable permission could not be set");
        }
    }

    private static void verifyDirectBinaryExtraction(Path root) throws Exception {
        byte[] payload = "fake-codex-windows-direct".getBytes(StandardCharsets.UTF_8);
        Path binary = root.resolve("codex-x86_64-pc-windows-msvc.exe");
        Files.write(binary, payload);
        Path output = root.resolve("binary-output");
        Files.createDirectories(output);
        CodexReleaseInstaller.extractArchive(
                binary,
                output,
                CodexReleaseInstaller.platformAssets("win32", "x86_64").stream()
                        .filter(asset -> "binary".equals(asset.archiveType()))
                        .findFirst()
                        .orElseThrow());
        require(Arrays.equals(payload, Files.readAllBytes(output.resolve("codex.exe"))),
                "Direct Windows binary extraction mismatch");
    }

    private static void verifyTarExtraction(Path root) throws Exception {
        byte[] payload = "fake-codex-macos".getBytes(StandardCharsets.UTF_8);
        Path archive = root.resolve("codex.tar.gz");
        writeTarGz(archive, "folder/codex-aarch64-apple-darwin", payload);
        Path output = root.resolve("tar-output");
        Files.createDirectories(output);
        CodexReleaseInstaller.extractArchive(
                archive,
                output,
                CodexReleaseInstaller.platformAsset("macosx", "aarch64"));
        require(Arrays.equals(payload, Files.readAllBytes(output.resolve("codex"))), "TAR extraction mismatch");
    }

    private static void verifyZipExtraction(Path root) throws Exception {
        byte[] payload = "fake-codex-windows".getBytes(StandardCharsets.UTF_8);
        Path archive = root.resolve("codex.zip");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(archive), StandardCharsets.UTF_8)) {
            output.putNextEntry(new ZipEntry("folder/codex-x86_64-pc-windows-msvc.exe"));
            output.write(payload);
            output.closeEntry();
        }
        Path output = root.resolve("zip-output");
        Files.createDirectories(output);
        CodexReleaseInstaller.PlatformAsset zipPlatform = CodexReleaseInstaller.platformAssets(
                "win32", "x86_64").stream()
                .filter(asset -> "codex-x86_64-pc-windows-msvc.zip".equals(asset.assetName()))
                .findFirst()
                .orElseThrow();
        CodexReleaseInstaller.extractArchive(archive, output, zipPlatform);
        require(Arrays.equals(payload, Files.readAllBytes(output.resolve("codex.exe"))), "ZIP extraction mismatch");
    }

    private static void writeTarGz(Path archive, String name, byte[] payload) throws IOException {
        try (OutputStream raw = Files.newOutputStream(archive);
                GZIPOutputStream gzip = new GZIPOutputStream(raw)) {
            writeTarEntry(gzip, name, payload, 0755);
            gzip.write(new byte[1024]);
        }
    }

    private static void writeTarEntry(OutputStream output, String name, byte[] payload, int mode)
            throws IOException {
        byte[] header = new byte[512];
        writeAscii(header, 0, 100, name);
        writeAscii(header, 100, 8, String.format("%07o", mode) + "\0");
        writeAscii(header, 108, 8, "0000000\0");
        writeAscii(header, 116, 8, "0000000\0");
        writeAscii(header, 124, 12, String.format("%011o", payload.length) + "\0");
        writeAscii(header, 136, 12, "00000000000\0");
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = '0';
        writeAscii(header, 257, 6, "ustar\0");
        int checksum = 0;
        for (byte value : header) {
            checksum += value & 0xff;
        }
        writeAscii(header, 148, 8, String.format("%06o\0 ", checksum));
        output.write(header);
        output.write(payload);
        int padding = (512 - (payload.length % 512)) % 512;
        output.write(new byte[padding]);
    }

    private static void writeAscii(byte[] target, int offset, int length, String value) {
        byte[] encoded = value.getBytes(StandardCharsets.US_ASCII);
        if (encoded.length > length) {
            throw new IllegalArgumentException("value too long");
        }
        System.arraycopy(encoded, 0, target, offset, encoded.length);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void delete(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (var walk = Files.walk(path)) {
            for (Path item : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(item);
            }
        }
    }
}
