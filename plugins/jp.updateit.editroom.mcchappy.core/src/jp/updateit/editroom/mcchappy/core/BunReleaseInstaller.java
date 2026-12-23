package jp.updateit.editroom.mcchappy.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads and installs an official Bun release into an application-managed
 * directory without changing the user's PATH or shell configuration.
 *
 * <p>The release asset and its SHA-256 digest are resolved through the official
 * GitHub Releases API. x64 installations intentionally use Bun's baseline
 * build for compatibility with older CPUs.</p>
 */
public final class BunReleaseInstaller {
    public static final String DEFAULT_VERSION = "latest";
    public static final URI DEFAULT_API_BASE = URI.create("https://api.github.com/");

    private static final int COPY_BUFFER_SIZE = 64 * 1024;

    /** Receives progress updates and supplies cancellation state. */
    public interface Progress {
        Progress NONE = new Progress() {
            @Override
            public void update(String message, long completed, long total) {
                // No-op.
            }

            @Override
            public boolean isCancelled() {
                return false;
            }
        };

        void update(String message, long completed, long total);

        boolean isCancelled();
    }

    /** Description of an official Bun release archive for one platform. */
    public record PlatformAsset(
            String os,
            String arch,
            String assetName,
            String archivedExecutableName,
            String installedExecutableName) {
        public PlatformAsset {
            Objects.requireNonNull(os, "os");
            Objects.requireNonNull(arch, "arch");
            Objects.requireNonNull(assetName, "assetName");
            Objects.requireNonNull(archivedExecutableName, "archivedExecutableName");
            Objects.requireNonNull(installedExecutableName, "installedExecutableName");
        }
    }

    /** Information for an application-managed Bun installation. */
    public record InstalledRuntime(
            String version,
            Path executable,
            String assetName,
            String sha256,
            Instant installedAt) {
        public InstalledRuntime {
            Objects.requireNonNull(version, "version");
            executable = Objects.requireNonNull(executable, "executable").toAbsolutePath().normalize();
            Objects.requireNonNull(assetName, "assetName");
            Objects.requireNonNull(sha256, "sha256");
            Objects.requireNonNull(installedAt, "installedAt");
        }
    }

    private record ReleaseAsset(String version, URI downloadUri, String assetName, String sha256, long size) {
    }

    private final Path installRoot;
    private final HttpClient httpClient;
    private final URI apiBase;
    private final String userAgent;

    public BunReleaseInstaller(Path installRoot, String clientVersion) {
        this(
                installRoot,
                createDefaultHttpClient(),
                DEFAULT_API_BASE,
                "EDITROOM-mc-chappy/" + sanitizeUserAgentVersion(clientVersion));
    }

    BunReleaseInstaller(Path installRoot, HttpClient httpClient, URI apiBase, String userAgent) {
        this.installRoot = Objects.requireNonNull(installRoot, "installRoot").toAbsolutePath().normalize();
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.apiBase = Objects.requireNonNull(apiBase, "apiBase");
        this.userAgent = Objects.requireNonNull(userAgent, "userAgent");
    }

    /** Downloads and atomically installs the requested Bun version. */
    public InstalledRuntime install(String requestedVersion, Progress suppliedProgress)
            throws IOException, InterruptedException {
        Progress progress = suppliedProgress == null ? Progress.NONE : suppliedProgress;
        String normalizedRequest = normalizeRequestedVersion(requestedVersion);
        PlatformAsset platform = currentPlatformAsset();

        progress.update("Resolving Bun release " + normalizedRequest, 0, -1);
        checkCancelled(progress);
        ReleaseAsset release = resolveRelease(normalizedRequest, platform);

        Files.createDirectories(installRoot);
        Path workDirectory = Files.createTempDirectory(installRoot, ".install-");
        Path archive = workDirectory.resolve(release.assetName());
        Path extracted = workDirectory.resolve("extracted");
        try {
            download(release, archive, progress);
            verifyDigest(archive, release.sha256());
            progress.update("Extracting " + release.assetName(), release.size(), release.size());
            checkCancelled(progress);
            Files.createDirectories(extracted);
            extractArchive(archive, extracted, platform);

            Path extractedExecutable = extracted.resolve(platform.installedExecutableName());
            if (!Files.isRegularFile(extractedExecutable)) {
                throw new IOException("Bun archive did not contain the expected executable: "
                        + platform.archivedExecutableName());
            }
            makeExecutable(extractedExecutable);

            Path finalDirectory = versionDirectory(release.version());
            Path stagingDirectory = installRoot.resolve("." + release.version() + ".staging");
            deleteRecursively(stagingDirectory);
            Files.createDirectories(stagingDirectory);
            Path stagedExecutable = stagingDirectory.resolve(platform.installedExecutableName());
            Files.move(extractedExecutable, stagedExecutable, StandardCopyOption.REPLACE_EXISTING);
            writeMetadata(stagingDirectory, release, platform);

            deleteRecursively(finalDirectory);
            moveDirectory(stagingDirectory, finalDirectory);
            Path installedExecutable = finalDirectory.resolve(platform.installedExecutableName());
            makeExecutable(installedExecutable);
            try {
                validateExecutable(installedExecutable);
            } catch (IOException | InterruptedException error) {
                deleteRecursively(finalDirectory);
                throw error;
            }
            writeActiveVersion(release.version());
            progress.update("Installed Bun " + release.version(), release.size(), release.size());
            return new InstalledRuntime(
                    release.version(),
                    installedExecutable,
                    release.assetName(),
                    release.sha256(),
                    Instant.now());
        } catch (CancellationException error) {
            throw error;
        } finally {
            deleteRecursively(workDirectory);
        }
    }

    /** Returns the active installation, falling back to the newest installed version. */
    public Optional<InstalledRuntime> findActiveInstalled() {
        String active = activeVersion();
        if (!active.isBlank()) {
            Optional<InstalledRuntime> installed = findInstalled(active);
            if (installed.isPresent()) {
                return installed;
            }
        }
        // A version directory can remain after an incomplete installation.
        for (String version : installedVersions().reversed()) {
            Optional<InstalledRuntime> installed = findInstalled(version);
            if (installed.isPresent()) {
                return installed;
            }
        }
        return Optional.empty();
    }

    public Optional<InstalledRuntime> findInstalled(String requestedVersion) {
        String version;
        try {
            version = normalizeRequestedVersion(requestedVersion);
        } catch (IllegalArgumentException error) {
            return Optional.empty();
        }
        if ("latest".equals(version)) {
            return findActiveInstalled();
        }
        PlatformAsset platform;
        try {
            platform = currentPlatformAsset();
        } catch (IllegalStateException error) {
            return Optional.empty();
        }
        Path directory = versionDirectory(version);
        Path executable = directory.resolve(platform.installedExecutableName());
        if (!isExecutable(executable)) {
            return Optional.empty();
        }
        Map<String, Object> metadata = readMetadata(directory.resolve("metadata.json"));
        String storedVersion = stringValue(metadata.get("version"), version);
        String assetName = stringValue(metadata.get("asset"), platform.assetName());
        String sha256 = stringValue(metadata.get("sha256"), "unknown");
        Instant installedAt = parseInstant(metadata.get("installedAt"));
        return Optional.of(new InstalledRuntime(storedVersion, executable, assetName, sha256, installedAt));
    }

    public List<String> installedVersions() {
        if (!Files.isDirectory(installRoot)) {
            return List.of();
        }
        ArrayList<String> versions = new ArrayList<>();
        try (var entries = Files.list(installRoot)) {
            entries.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-.][0-9A-Za-z.-]+)?"))
                    .forEach(versions::add);
        } catch (IOException ignored) {
            return List.of();
        }
        versions.sort(BunReleaseInstaller::compareVersions);
        return List.copyOf(versions);
    }

    public Path installRoot() {
        return installRoot;
    }

    public static PlatformAsset currentPlatformAsset() {
        return platformAsset(normalizedOs(), normalizedArch(), isMuslLinux());
    }

    static PlatformAsset platformAsset(String os, String arch) {
        return platformAsset(os, arch, false);
    }

    static PlatformAsset platformAsset(String os, String arch, boolean musl) {
        return switch (os + "/" + arch) {
            case "macosx/aarch64" -> asset(os, arch, "bun-darwin-aarch64.zip", "bun");
            case "macosx/x86_64" -> asset(os, arch, "bun-darwin-x64-baseline.zip", "bun");
            case "linux/aarch64" -> asset(os, arch,
                    musl ? "bun-linux-aarch64-musl.zip" : "bun-linux-aarch64.zip", "bun");
            case "linux/x86_64" -> asset(os, arch,
                    musl ? "bun-linux-x64-musl-baseline.zip" : "bun-linux-x64-baseline.zip", "bun");
            case "win32/aarch64" -> asset(os, arch, "bun-windows-aarch64.zip", "bun.exe");
            case "win32/x86_64" -> asset(os, arch, "bun-windows-x64-baseline.zip", "bun.exe");
            default -> throw new IllegalStateException(
                    "Managed Bun downloads are not supported for " + os + "/" + arch);
        };
    }

    static void extractArchive(Path archive, Path destination, PlatformAsset platform) throws IOException {
        boolean found = false;
        try (ZipInputStream input = new ZipInputStream(
                new BufferedInputStream(Files.newInputStream(archive)), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (!entry.isDirectory() && fileName(entry.getName()).equals(platform.archivedExecutableName())) {
                    Path target = destination.resolve(platform.installedExecutableName());
                    Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
                    found = true;
                    break;
                }
            }
        }
        if (!found) {
            throw new IOException("ZIP does not contain " + platform.archivedExecutableName());
        }
    }

    private static PlatformAsset asset(String os, String arch, String assetName, String executable) {
        return new PlatformAsset(os, arch, assetName, executable, executable);
    }

    private ReleaseAsset resolveRelease(String requestedVersion, PlatformAsset platform)
            throws IOException, InterruptedException {
        URI endpoint = "latest".equals(requestedVersion)
                ? apiBase.resolve("repos/oven-sh/bun/releases/latest")
                : apiBase.resolve("repos/oven-sh/bun/releases/tags/bun-v" + requestedVersion);
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", userAgent)
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IOException("GitHub Bun release lookup failed with HTTP " + response.statusCode()
                    + " for " + requestedVersion);
        }
        Map<String, Object> release = MiniJson.parseObject(response.body());
        String resolvedVersion = normalizeReleaseTag(stringValue(release.get("tag_name"), ""));
        for (Object item : JsonValues.array(release.get("assets"))) {
            Map<String, Object> asset = JsonValues.object(item);
            if (!platform.assetName().equals(JsonValues.string(asset.get("name")))) {
                continue;
            }
            String url = JsonValues.string(asset.get("browser_download_url"));
            String digest = JsonValues.string(asset.get("digest"));
            long size = JsonValues.longValueOrDefault(asset.get("size"), -1);
            if (url == null || !url.startsWith("https://github.com/oven-sh/bun/releases/download/")) {
                throw new IOException("Bun release asset has an unexpected download URL");
            }
            if (digest == null || !digest.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
                throw new IOException("GitHub did not provide a SHA-256 digest for " + platform.assetName());
            }
            String sha256 = digest.substring("sha256:".length()).toLowerCase(Locale.ROOT);
            if (!sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("Invalid SHA-256 digest returned for " + platform.assetName());
            }
            return new ReleaseAsset(resolvedVersion, URI.create(url), platform.assetName(), sha256, size);
        }
        throw new IOException("Bun " + resolvedVersion + " does not publish asset " + platform.assetName());
    }

    private void download(ReleaseAsset release, Path destination, Progress progress)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(release.downloadUri())
                .timeout(Duration.ofMinutes(10))
                .header("Accept", "application/octet-stream")
                .header("User-Agent", userAgent)
                .GET()
                .build();
        HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            response.body().close();
            throw new IOException("Bun download failed with HTTP " + response.statusCode());
        }
        long total = release.size() > 0
                ? release.size()
                : response.headers().firstValueAsLong("Content-Length").orElse(-1);
        long completed = 0;
        try (InputStream input = new BufferedInputStream(response.body());
                OutputStream output = new BufferedOutputStream(Files.newOutputStream(destination))) {
            byte[] buffer = new byte[COPY_BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                checkCancelled(progress);
                if (read == 0) {
                    continue;
                }
                output.write(buffer, 0, read);
                completed += read;
                progress.update("Downloading " + release.assetName(), completed, total);
            }
        } catch (CancellationException error) {
            Files.deleteIfExists(destination);
            throw error;
        }
        if (release.size() > 0 && completed != release.size()) {
            throw new IOException("Downloaded Bun size mismatch: expected " + release.size() + ", got " + completed);
        }
    }

    private static void verifyDigest(Path archive, String expected) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream raw = Files.newInputStream(archive);
                DigestInputStream input = new DigestInputStream(raw, digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        if (!actual.equalsIgnoreCase(expected)) {
            throw new IOException("SHA-256 mismatch for downloaded Bun archive. Expected "
                    + expected + ", got " + actual);
        }
    }

    private static void validateExecutable(Path executable) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(executable.toString(), "--version")
                .redirectErrorStream(true)
                .start();
        boolean finished = process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new IOException("Downloaded Bun executable did not respond to --version");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (process.exitValue() != 0 || output.isBlank()) {
            throw new IOException("Downloaded Bun executable failed validation (exit "
                    + process.exitValue() + "): " + output);
        }
    }

    private static void writeMetadata(Path directory, ReleaseAsset release, PlatformAsset platform)
            throws IOException {
        Map<String, Object> metadata = Map.of(
                "version", release.version(),
                "asset", release.assetName(),
                "sha256", release.sha256(),
                "os", platform.os(),
                "arch", platform.arch(),
                "installedAt", Instant.now().toString());
        Files.writeString(
                directory.resolve("metadata.json"),
                MiniJson.stringify(metadata) + System.lineSeparator(),
                StandardCharsets.UTF_8);
    }

    private void writeActiveVersion(String version) throws IOException {
        Path temporary = installRoot.resolve(".active.json.tmp");
        Path active = installRoot.resolve("active.json");
        Files.writeString(
                temporary,
                MiniJson.stringify(Map.of("version", version)) + System.lineSeparator(),
                StandardCharsets.UTF_8);
        try {
            Files.move(temporary, active, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicMoveError) {
            Files.move(temporary, active, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String activeVersion() {
        Map<String, Object> active = readMetadata(installRoot.resolve("active.json"));
        String version = stringValue(active.get("version"), "");
        // "latest" is a lookup request, not an installed version.
        return "latest".equalsIgnoreCase(version.trim()) ? "" : version;
    }

    private static Map<String, Object> readMetadata(Path path) {
        if (!Files.isRegularFile(path)) {
            return Map.of();
        }
        try {
            return MiniJson.parseObject(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) {
            return Map.of();
        }
    }

    private static String normalizeRequestedVersion(String value) {
        String version = value == null ? "" : value.trim();
        if (version.isEmpty() || version.equalsIgnoreCase("latest")) {
            return "latest";
        }
        if (version.startsWith("bun-v")) {
            version = version.substring("bun-v".length());
        } else if (version.startsWith("v")) {
            version = version.substring(1);
        }
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-.][0-9A-Za-z.-]+)?")) {
            throw new IllegalArgumentException("Invalid Bun version: " + value);
        }
        return version;
    }

    private static String normalizeReleaseTag(String tag) throws IOException {
        try {
            return normalizeRequestedVersion(tag);
        } catch (IllegalArgumentException error) {
            throw new IOException("Unexpected Bun release tag: " + tag, error);
        }
    }

    private Path versionDirectory(String version) {
        return installRoot.resolve(version).normalize();
    }

    private static void moveDirectory(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicMoveError) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void makeExecutable(Path executable) throws IOException {
        if ("win32".equals(normalizedOs())) {
            return;
        }
        if (!executable.toFile().setExecutable(true, true) && !Files.isExecutable(executable)) {
            throw new IOException("Unable to set executable permission on " + executable);
        }
    }

    private static boolean isExecutable(Path executable) {
        return Files.isRegularFile(executable)
                && ("win32".equals(normalizedOs()) || Files.isExecutable(executable));
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) {
                    throw error;
                }
                Files.deleteIfExists(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void checkCancelled(Progress progress) {
        if (progress.isCancelled()) {
            throw new CancellationException("Bun download was cancelled");
        }
    }

    private static HttpClient createDefaultHttpClient() {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL);
        ProxySelector proxy = ProxySelector.getDefault();
        if (proxy != null) {
            builder.proxy(proxy);
        }
        return builder.build();
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static String sanitizeUserAgentVersion(String version) {
        String value = version == null ? "unknown" : version.trim();
        return value.isEmpty() ? "unknown" : value.replaceAll("[^0-9A-Za-z._-]", "-");
    }

    private static String fileName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String stringValue(Object value, String defaultValue) {
        String string = JsonValues.string(value);
        return string == null || string.isBlank() ? defaultValue : string;
    }

    private static Instant parseInstant(Object value) {
        String string = JsonValues.string(value);
        if (string == null) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(string);
        } catch (RuntimeException ignored) {
            return Instant.EPOCH;
        }
    }

    private static int compareVersions(String left, String right) {
        return ManagedRuntimeVersions.compare(left, right);
    }

    private static boolean isMuslLinux() {
        return "linux".equals(normalizedOs()) && Files.isRegularFile(Path.of("/etc/alpine-release"));
    }

    private static String normalizedOs() {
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

    private static String normalizedArch() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.equals("arm64") || arch.equals("aarch64")) {
            return "aarch64";
        }
        if (arch.equals("amd64") || arch.equals("x86_64")) {
            return "x86_64";
        }
        return arch;
    }
}
