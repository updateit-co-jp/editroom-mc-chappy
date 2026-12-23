package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class BunRuntimeInstallerTestMain {
    private BunRuntimeInstallerTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("bun-runtime-installer-test-");
        try {
            verifyPlatformMappings();
            verifyUnixExtraction(root);
            verifyWindowsExtraction(root);
            verifyInstalledVersionDiscovery(root);
            System.out.println("BUN RUNTIME INSTALLER TEST PASSED");
        } finally {
            delete(root);
        }
    }

    private static void verifyPlatformMappings() {
        require("bun-darwin-aarch64.zip".equals(
                BunReleaseInstaller.platformAsset("macosx", "aarch64").assetName()),
                "macOS ARM64 asset mismatch");
        require("bun-darwin-x64-baseline.zip".equals(
                BunReleaseInstaller.platformAsset("macosx", "x86_64").assetName()),
                "macOS x64 baseline asset mismatch");
        require("bun-linux-x64-baseline.zip".equals(
                BunReleaseInstaller.platformAsset("linux", "x86_64", false).assetName()),
                "Linux glibc x64 baseline asset mismatch");
        require("bun-linux-x64-musl-baseline.zip".equals(
                BunReleaseInstaller.platformAsset("linux", "x86_64", true).assetName()),
                "Linux musl x64 baseline asset mismatch");
        require("bun-linux-aarch64-musl.zip".equals(
                BunReleaseInstaller.platformAsset("linux", "aarch64", true).assetName()),
                "Linux musl ARM64 asset mismatch");
        require("bun-windows-x64-baseline.zip".equals(
                BunReleaseInstaller.platformAsset("win32", "x86_64").assetName()),
                "Windows x64 baseline asset mismatch");
        require("bun-windows-aarch64.zip".equals(
                BunReleaseInstaller.platformAsset("win32", "aarch64").assetName()),
                "Windows ARM64 asset mismatch");
    }

    private static void verifyUnixExtraction(Path root) throws Exception {
        byte[] payload = "fake-bun-unix".getBytes(StandardCharsets.UTF_8);
        Path archive = root.resolve("bun-unix.zip");
        writeZip(archive, "bun-linux-x64-baseline/bun", payload);
        Path output = root.resolve("unix-output");
        Files.createDirectories(output);
        BunReleaseInstaller.extractArchive(
                archive,
                output,
                BunReleaseInstaller.platformAsset("linux", "x86_64"));
        require(Arrays.equals(payload, Files.readAllBytes(output.resolve("bun"))),
                "Unix Bun ZIP extraction mismatch");
    }

    private static void verifyWindowsExtraction(Path root) throws Exception {
        byte[] payload = "fake-bun-windows".getBytes(StandardCharsets.UTF_8);
        Path archive = root.resolve("bun-windows.zip");
        writeZip(archive, "bun-windows-x64-baseline/bun.exe", payload);
        Path output = root.resolve("windows-output");
        Files.createDirectories(output);
        BunReleaseInstaller.extractArchive(
                archive,
                output,
                BunReleaseInstaller.platformAsset("win32", "x86_64"));
        require(Arrays.equals(payload, Files.readAllBytes(output.resolve("bun.exe"))),
                "Windows Bun ZIP extraction mismatch");
    }

    private static void verifyInstalledVersionDiscovery(Path root) throws Exception {
        Path installRoot = root.resolve("managed");
        String executableName = BunReleaseInstaller.currentPlatformAsset().installedExecutableName();
        Path older = installRoot.resolve("1.9.0").resolve(executableName);
        Path newer = installRoot.resolve("1.10.0").resolve(executableName);
        Files.createDirectories(older.getParent());
        Files.createDirectories(newer.getParent());
        Files.writeString(older, "old", StandardCharsets.UTF_8);
        Files.writeString(newer, "new", StandardCharsets.UTF_8);
        if (!"win32".equals(normalizedOs())) {
            older.toFile().setExecutable(true, true);
            newer.toFile().setExecutable(true, true);
        }
        Path preview = installRoot.resolve("1.10.0-beta.1").resolve(executableName);
        Files.createDirectories(preview.getParent());
        Files.copy(newer, preview, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        BunReleaseInstaller installer = new BunReleaseInstaller(installRoot, "test");
        var active = installer.findActiveInstalled();
        require(active.isPresent(), "Newest installed Bun must be detected without active metadata");
        require("1.10.0".equals(active.orElseThrow().version()),
                "Semantic version ordering must select 1.10.0 over 1.9.0");
        Files.createDirectories(installRoot.resolve("1.11.0"));
        Files.writeString(installRoot.resolve("active.json"), "{\"version\":\"1.11.0\"}");
        require(installer.findInstalled("1.11.0").isEmpty(), "A pinned incomplete Bun must not fall back");
        require("1.10.0".equals(installer.findActiveInstalled().orElseThrow().version()),
                "A newer empty directory must not hide an installed Bun");
        Files.writeString(installRoot.resolve("active.json"), "{\"version\":\"latest\"}");
        require("1.10.0".equals(installer.findInstalled("latest").orElseThrow().version()),
                "A non-concrete active marker must defer to the newest usable Bun");
    }

    private static void writeZip(Path archive, String name, byte[] payload) throws IOException {
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(archive), StandardCharsets.UTF_8)) {
            output.putNextEntry(new ZipEntry(name));
            output.write(payload);
            output.closeEntry();
        }
    }

    private static String normalizedOs() {
        String value = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (value.contains("win")) {
            return "win32";
        }
        return value;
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
