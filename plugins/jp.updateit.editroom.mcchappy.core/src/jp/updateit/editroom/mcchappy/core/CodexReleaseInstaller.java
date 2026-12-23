package jp.updateit.editroom.mcchappy.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads and installs an official OpenAI Codex CLI release into an
 * application-managed directory.
 *
 * <p>The release is resolved through the official GitHub Releases API. The
 * SHA-256 digest returned for the selected asset is mandatory and is verified
 * before extraction.</p>
 */
public final class CodexReleaseInstaller {
    public static final String DEFAULT_VERSION = "latest";
    public static final URI DEFAULT_API_BASE = URI.create("https://api.github.com/");

    private static final int COPY_BUFFER_SIZE = 64 * 1024;
    private static final int TAR_BLOCK_SIZE = 512;
    private static final String PACKAGE_ARCHIVE_TYPE = "package.tar.gz";
    private static final String PACKAGE_MANIFEST_NAME = "codex-package.json";
    private static final String CODE_MODE_HOST_NAME = "codex-code-mode-host";
    private static final String CODE_MODE_HOST_REQUIRED_FROM_VERSION = "0.144.0";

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

    /** Description of the selected official release asset. */
    public record PlatformAsset(
            String os,
            String arch,
            String assetName,
            String archiveType,
            String archivedExecutableName,
            String installedExecutableName) {
        public PlatformAsset {
            Objects.requireNonNull(os, "os");
            Objects.requireNonNull(arch, "arch");
            Objects.requireNonNull(assetName, "assetName");
            Objects.requireNonNull(archiveType, "archiveType");
            Objects.requireNonNull(archivedExecutableName, "archivedExecutableName");
            Objects.requireNonNull(installedExecutableName, "installedExecutableName");
        }
    }

    /** Information persisted for a successfully installed managed runtime. */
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

    private record ReleaseAsset(
            String version,
            URI downloadUri,
            String assetName,
            String sha256,
            long size,
            PlatformAsset platform) {
    }

    private final Path installRoot;
    private final HttpClient httpClient;
    private final URI apiBase;
    private final String userAgent;

    public CodexReleaseInstaller(Path installRoot, String clientVersion) {
        this(
                installRoot,
                createDefaultHttpClient(),
                DEFAULT_API_BASE,
                "EDITROOM-mc-chappy/" + sanitizeUserAgentVersion(clientVersion));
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

    CodexReleaseInstaller(Path installRoot, HttpClient httpClient, URI apiBase, String userAgent) {
        this.installRoot = Objects.requireNonNull(installRoot, "installRoot").toAbsolutePath().normalize();
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.apiBase = Objects.requireNonNull(apiBase, "apiBase");
        this.userAgent = Objects.requireNonNull(userAgent, "userAgent");
    }

    /** Downloads and atomically installs the requested version. "latest" is accepted. */
    public InstalledRuntime install(String requestedVersion, Progress suppliedProgress)
            throws IOException, InterruptedException {
        Progress progress = suppliedProgress == null ? Progress.NONE : suppliedProgress;
        String normalizedRequest = normalizeRequestedVersion(requestedVersion);
        PlatformAsset platform = currentPlatformAsset();

        progress.update("Resolving Codex release " + normalizedRequest, 0, -1);
        checkCancelled(progress);
        ReleaseAsset release = resolveRelease(normalizedRequest, platform);
        if ("latest".equals(normalizedRequest)) {
            Optional<InstalledRuntime> current = findInstalled(release.version());
            if (current.isPresent()) {
                Files.createDirectories(installRoot);
                writeActiveVersion(release.version());
                progress.update("Codex " + release.version() + " is already up to date", 0, 0);
                return current.get();
            }
        }
        return installResolvedRelease(release, progress);
    }

    private InstalledRuntime installResolvedRelease(ReleaseAsset release, Progress progress)
            throws IOException, InterruptedException {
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
            PlatformAsset resolvedPlatform = release.platform();
            extractArchive(archive, extracted, resolvedPlatform);

            Path extractedExecutable = safeResolve(extracted, resolvedPlatform.installedExecutableName());
            if (!Files.isRegularFile(extractedExecutable)) {
                throw new IOException("Codex release asset did not contain the expected executable: "
                        + resolvedPlatform.archivedExecutableName());
            }
            makeExecutable(extractedExecutable);

            Path finalDirectory = versionDirectory(release.version());
            Path stagingDirectory = installRoot.resolve("." + release.version() + ".staging");
            deleteRecursively(stagingDirectory);
            if (isPackageAsset(resolvedPlatform)) {
                validatePackageInstallation(extracted, resolvedPlatform);
                moveDirectory(extracted, stagingDirectory);
            } else {
                Files.createDirectories(stagingDirectory);
                Path stagedExecutable = safeResolve(stagingDirectory, resolvedPlatform.installedExecutableName());
                Files.createDirectories(stagedExecutable.getParent());
                Files.move(extractedExecutable, stagedExecutable, StandardCopyOption.REPLACE_EXISTING);
            }
            writeMetadata(stagingDirectory, release, resolvedPlatform);

            deleteRecursively(finalDirectory);
            moveDirectory(stagingDirectory, finalDirectory);
            Path installedExecutable = safeResolve(finalDirectory, resolvedPlatform.installedExecutableName());
            makeExecutable(installedExecutable);
            writeActiveVersion(release.version());
            progress.update("Installed Codex " + release.version(), release.size(), release.size());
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
        PlatformAsset legacyPlatform;
        PlatformAsset packagePlatform;
        try {
            legacyPlatform = currentPlatformAsset();
            packagePlatform = packageAsset(legacyPlatform.os(), legacyPlatform.arch());
        } catch (IllegalStateException error) {
            return Optional.empty();
        }
        Path directory = versionDirectory(version);
        Map<String, Object> metadata = readMetadata(directory.resolve("metadata.json"));
        String storedVersion = stringValue(metadata.get("version"), version);
        Path executable = installedExecutable(directory, storedVersion, packagePlatform, legacyPlatform);
        if (executable == null) {
            return Optional.empty();
        }
        String assetName = stringValue(metadata.get("asset"),
                executable.equals(safeResolveUnchecked(directory, packagePlatform.installedExecutableName()))
                        ? packagePlatform.assetName()
                        : legacyPlatform.assetName());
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
        versions.sort(CodexReleaseInstaller::compareVersions);
        return List.copyOf(versions);
    }

    public void remove(String requestedVersion) throws IOException {
        String version = normalizeRequestedVersion(requestedVersion);
        if ("latest".equals(version)) {
            throw new IllegalArgumentException("Specify the installed numeric version to remove");
        }
        deleteRecursively(versionDirectory(version));
        repairActiveVersion();
    }

    private void repairActiveVersion() throws IOException {
        String active = activeVersion();
        if (active.isBlank()) {
            return;
        }
        if (findInstalled(active).isPresent()) {
            return;
        }
        Optional<String> replacement = installedVersions().stream()
                .filter(version -> findInstalled(version).isPresent())
                .max(CodexReleaseInstaller::compareVersions);
        if (replacement.isPresent()) {
            writeActiveVersion(replacement.get());
        } else {
            Files.deleteIfExists(installRoot.resolve("active.json"));
            Files.deleteIfExists(installRoot.resolve(".active.json.tmp"));
        }
    }

    public Path installRoot() {
        return installRoot;
    }

    public static PlatformAsset currentPlatformAsset() {
        return platformAsset(normalizedOs(), normalizedArch());
    }

    static PlatformAsset platformAsset(String os, String arch) {
        return platformAssets(os, arch).get(0);
    }

    /**
     * Returns the canonical package asset for a supported platform. Published
     * asset selection prefers this package so the code-mode host and runtime
     * helpers stay beside the Codex entrypoint. Legacy single-binary assets are
     * retained separately as fallbacks for older pinned releases.
     */
    static PlatformAsset packageAsset(String os, String arch) {
        String target = switch (os + "/" + arch) {
            case "macosx/aarch64" -> "aarch64-apple-darwin";
            case "macosx/x86_64" -> "x86_64-apple-darwin";
            case "linux/aarch64" -> "aarch64-unknown-linux-musl";
            case "linux/x86_64" -> "x86_64-unknown-linux-musl";
            case "win32/x86_64" -> "x86_64-pc-windows-msvc";
            case "win32/aarch64" -> "aarch64-pc-windows-msvc";
            default -> throw new IllegalStateException(
                    "Managed Codex downloads are not supported for " + os + "/" + arch);
        };
        String executable = "bin/codex" + ("win32".equals(os) ? ".exe" : "");
        return new PlatformAsset(
                os, arch,
                "codex-package-" + target + ".tar.gz",
                PACKAGE_ARCHIVE_TYPE,
                executable,
                executable);
    }

    private static List<PlatformAsset> publishedAssetCandidates(String version, String os, String arch) {
        ArrayList<PlatformAsset> candidates = new ArrayList<>();
        if (codeModeHostRequired(version)) {
            // Code Mode moved to the companion host in 0.144.0. From that boundary on,
            // only accept the canonical package so a successful install is guaranteed to
            // contain the matching host and helper binaries. Falling back to a legacy
            // single codex binary creates an installation that fails later at tool time.
            candidates.add(packageAsset(os, arch));
        } else {
            // Preserve the pre-0.144 release behavior for pinned legacy CLIs. Those
            // releases were intentionally distributed as a single executable archive.
            candidates.addAll(platformAssets(os, arch));
            candidates.add(packageAsset(os, arch));
        }
        return List.copyOf(candidates);
    }

    static List<PlatformAsset> platformAssets(String os, String arch) {
        return switch (os + "/" + arch) {
            case "macosx/aarch64" -> List.of(new PlatformAsset(
                    os, arch,
                    "codex-aarch64-apple-darwin.tar.gz",
                    "tar.gz",
                    "codex-aarch64-apple-darwin",
                    "codex"));
            case "macosx/x86_64" -> List.of(new PlatformAsset(
                    os, arch,
                    "codex-x86_64-apple-darwin.tar.gz",
                    "tar.gz",
                    "codex-x86_64-apple-darwin",
                    "codex"));
            case "linux/aarch64" -> List.of(new PlatformAsset(
                    os, arch,
                    "codex-aarch64-unknown-linux-musl.tar.gz",
                    "tar.gz",
                    "codex-aarch64-unknown-linux-musl",
                    "codex"));
            case "linux/x86_64" -> List.of(new PlatformAsset(
                    os, arch,
                    "codex-x86_64-unknown-linux-musl.tar.gz",
                    "tar.gz",
                    "codex-x86_64-unknown-linux-musl",
                    "codex"));
            case "win32/x86_64" -> windowsAssets(os, arch, "x86_64");
            case "win32/aarch64" -> windowsAssets(os, arch, "aarch64");
            default -> throw new IllegalStateException(
                    "Managed Codex downloads are not supported for " + os + "/" + arch);
        };
    }

    private static List<PlatformAsset> windowsAssets(String os, String arch, String targetArch) {
        String stem = "codex-" + targetArch + "-pc-windows-msvc.exe";
        return List.of(
                new PlatformAsset(os, arch, stem + ".zip", "zip", stem, "codex.exe"),
                new PlatformAsset(os, arch, stem, "binary", stem, "codex.exe"),
                new PlatformAsset(os, arch, stem.substring(0, stem.length() - ".exe".length()) + ".zip",
                        "zip", stem, "codex.exe"),
                new PlatformAsset(os, arch, stem + ".tar.gz", "tar.gz", stem, "codex.exe"));
    }

    static Optional<PlatformAsset> selectPublishedAsset(
            String version,
            String os,
            String arch,
            List<String> publishedAssetNames) {
        Objects.requireNonNull(publishedAssetNames, "publishedAssetNames");
        for (PlatformAsset candidate : publishedAssetCandidates(version, os, arch)) {
            if (publishedAssetNames.contains(candidate.assetName())) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    static void extractArchive(Path archive, Path destination, PlatformAsset platform) throws IOException {
        if (isPackageAsset(platform)) {
            extractPackageTarGz(archive, destination);
        } else if ("binary".equals(platform.archiveType())) {
            Files.copy(
                    archive,
                    destination.resolve(platform.installedExecutableName()),
                    StandardCopyOption.REPLACE_EXISTING);
        } else if ("tar.gz".equals(platform.archiveType())) {
            extractTarGz(archive, destination, platform);
        } else if ("zip".equals(platform.archiveType())) {
            extractZip(archive, destination, platform);
        } else {
            throw new IOException("Unsupported archive type: " + platform.archiveType());
        }
    }

    private ReleaseAsset resolveRelease(String requestedVersion, PlatformAsset platform)
            throws IOException, InterruptedException {
        URI endpoint = "latest".equals(requestedVersion)
                ? apiBase.resolve("repos/openai/codex/releases/latest")
                : apiBase.resolve("repos/openai/codex/releases/tags/rust-v" + requestedVersion);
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
            throw new IOException("GitHub release lookup failed with HTTP " + response.statusCode()
                    + " for " + requestedVersion);
        }
        Map<String, Object> release = MiniJson.parseObject(response.body());
        String tagName = stringValue(release.get("tag_name"), "");
        String resolvedVersion = normalizeReleaseTag(tagName);
        Map<String, Map<String, Object>> assetsByName = new java.util.LinkedHashMap<>();
        for (Object item : JsonValues.array(release.get("assets"))) {
            Map<String, Object> asset = JsonValues.object(item);
            String name = JsonValues.string(asset.get("name"));
            if (name != null && !name.isBlank()) {
                assetsByName.put(name, asset);
            }
        }

        Optional<PlatformAsset> selectedPlatform = selectPublishedAsset(
                resolvedVersion,
                platform.os(),
                platform.arch(),
                List.copyOf(assetsByName.keySet()));
        if (selectedPlatform.isEmpty()) {
            mergePagedReleaseAssets(release, assetsByName);
            selectedPlatform = selectPublishedAsset(
                    resolvedVersion,
                    platform.os(),
                    platform.arch(),
                    List.copyOf(assetsByName.keySet()));
        }
        if (selectedPlatform.isEmpty()) {
            String expected = String.join(", ", publishedAssetCandidates(
                    resolvedVersion, platform.os(), platform.arch()).stream()
                    .map(PlatformAsset::assetName)
                    .toList());
            throw new IOException("Codex " + resolvedVersion
                    + " does not publish a supported asset for "
                    + platform.os() + "/" + platform.arch()
                    + ". Expected one of: " + expected);
        }
        PlatformAsset publishedPlatform = selectedPlatform.get();
        Map<String, Object> asset = assetsByName.get(publishedPlatform.assetName());
        if (asset == null) {
            throw new IOException("Codex " + resolvedVersion + " does not publish a supported asset for "
                    + platform.os() + "/" + platform.arch());
        }
        String url = JsonValues.string(asset.get("browser_download_url"));
        String digest = JsonValues.string(asset.get("digest"));
        long size = JsonValues.longValueOrDefault(asset.get("size"), -1);
        if (url == null || !url.startsWith("https://github.com/openai/codex/releases/download/")) {
            throw new IOException("Release asset has an unexpected download URL");
        }
        if (digest == null || !digest.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
            throw new IOException("GitHub did not provide a SHA-256 digest for "
                    + publishedPlatform.assetName());
        }
        String sha256 = digest.substring("sha256:".length()).toLowerCase(Locale.ROOT);
        if (!sha256.matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid SHA-256 digest returned for "
                    + publishedPlatform.assetName());
        }
        return new ReleaseAsset(
                resolvedVersion,
                URI.create(url),
                publishedPlatform.assetName(),
                sha256,
                size,
                publishedPlatform);
    }

    private void mergePagedReleaseAssets(
            Map<String, Object> release,
            Map<String, Map<String, Object>> assetsByName) throws IOException, InterruptedException {
        String assetsUrl = JsonValues.string(release.get("assets_url"));
        if (assetsUrl == null || assetsUrl.isBlank()) {
            return;
        }
        URI endpoint;
        try {
            endpoint = URI.create(assetsUrl);
        } catch (IllegalArgumentException error) {
            throw new IOException("GitHub release returned an invalid assets_url", error);
        }
        if (!Objects.equals(endpoint.getScheme(), apiBase.getScheme())
                || !Objects.equals(endpoint.getHost(), apiBase.getHost())) {
            throw new IOException("GitHub release returned an unexpected assets_url host");
        }

        // GitHub releases can now contain well over 100 assets. The embedded assets
        // array in release metadata is not a safe way to discover a late-listed
        // canonical package, so page the dedicated release-assets endpoint on demand.
        for (int page = 1; page <= 20; page++) {
            String separator = endpoint.getRawQuery() == null ? "?" : "&";
            URI pageUri = URI.create(endpoint + separator + "per_page=100&page=" + page);
            HttpRequest request = HttpRequest.newBuilder(pageUri)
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
                throw new IOException("GitHub release asset lookup failed with HTTP "
                        + response.statusCode());
            }
            List<Object> pageAssets = JsonValues.array(MiniJson.parse(response.body()));
            for (Object item : pageAssets) {
                Map<String, Object> asset = JsonValues.object(item);
                String name = JsonValues.string(asset.get("name"));
                if (name != null && !name.isBlank()) {
                    assetsByName.put(name, asset);
                }
            }
            if (pageAssets.size() < 100) {
                return;
            }
        }
        throw new IOException("GitHub release publishes more assets than the managed installer safety limit");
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
            throw new IOException("Codex download failed with HTTP " + response.statusCode());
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
            throw new IOException("Downloaded size mismatch: expected " + release.size() + ", got " + completed);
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
            throw new IOException("SHA-256 mismatch for downloaded Codex archive. Expected "
                    + expected + ", got " + actual);
        }
    }

    private static void extractZip(Path archive, Path destination, PlatformAsset platform) throws IOException {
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

    private static void extractTarGz(Path archive, Path destination, PlatformAsset platform) throws IOException {
        boolean found = false;
        byte[] header = new byte[TAR_BLOCK_SIZE];
        try (InputStream input = new GZIPInputStream(
                new BufferedInputStream(Files.newInputStream(archive)))) {
            while (true) {
                int headerBytes = readBlock(input, header);
                if (headerBytes == 0) {
                    break;
                }
                if (headerBytes != TAR_BLOCK_SIZE) {
                    throw new EOFException("Truncated TAR header");
                }
                if (isZeroBlock(header)) {
                    break;
                }
                String name = tarString(header, 0, 100);
                String prefix = tarString(header, 345, 155);
                if (!prefix.isBlank()) {
                    name = prefix + "/" + name;
                }
                long size = tarOctal(header, 124, 12);
                int type = header[156] & 0xff;
                boolean regular = type == 0 || type == '0';
                if (regular && fileName(name).equals(platform.archivedExecutableName())) {
                    Path target = destination.resolve(platform.installedExecutableName());
                    try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(target))) {
                        copyExact(input, output, size);
                    }
                    found = true;
                } else {
                    skipExact(input, size);
                }
                long padding = (TAR_BLOCK_SIZE - (size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE;
                skipExact(input, padding);
                if (found) {
                    break;
                }
            }
        }
        if (!found) {
            throw new IOException("TAR archive does not contain " + platform.archivedExecutableName());
        }
    }

    private static boolean isPackageAsset(PlatformAsset platform) {
        return PACKAGE_ARCHIVE_TYPE.equals(platform.archiveType());
    }

    private static Path installedExecutable(
            Path directory,
            String version,
            PlatformAsset packagePlatform,
            PlatformAsset legacyPlatform) {
        Path packageExecutable = safeResolveUnchecked(directory, packagePlatform.installedExecutableName());
        if (isCompletePackageInstallation(directory, packagePlatform) && isExecutable(packageExecutable)) {
            return packageExecutable;
        }

        Path legacyExecutable = safeResolveUnchecked(directory, legacyPlatform.installedExecutableName());
        if (!isExecutable(legacyExecutable)) {
            return null;
        }
        if (codeModeHostRequired(version) && !isExecutable(codeModeHostSibling(legacyExecutable))) {
            return null;
        }
        return legacyExecutable;
    }

    private static boolean codeModeHostRequired(String version) {
        return isVersionAtLeast(version, CODE_MODE_HOST_REQUIRED_FROM_VERSION);
    }

    /** Returns whether a concrete Codex CLI version is at least the supplied boundary. */
    public static boolean isVersionAtLeast(String version, String minimumVersion) {
        if (version == null || version.isBlank() || minimumVersion == null || minimumVersion.isBlank()) {
            return false;
        }
        try {
            String normalizedVersion = normalizeRequestedVersion(version);
            String normalizedMinimum = normalizeRequestedVersion(minimumVersion);
            if ("latest".equals(normalizedVersion) || "latest".equals(normalizedMinimum)) {
                return false;
            }
            return compareCapabilityVersions(normalizedVersion, normalizedMinimum) >= 0;
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    private static Path codeModeHostSibling(Path codexExecutable) {
        String suffix = "win32".equals(normalizedOs()) ? ".exe" : "";
        return codexExecutable.resolveSibling(CODE_MODE_HOST_NAME + suffix);
    }

    private static boolean isCompletePackageInstallation(Path directory, PlatformAsset platform) {
        try {
            validatePackageInstallation(directory, platform);
            return true;
        } catch (IOException error) {
            return false;
        }
    }

    private static void validatePackageInstallation(Path directory, PlatformAsset platform) throws IOException {
        requireRegularFile(directory, PACKAGE_MANIFEST_NAME);
        requireRuntimeExecutable(directory, platform, platform.installedExecutableName());
        String suffix = "win32".equals(platform.os()) ? ".exe" : "";
        requireRuntimeExecutable(directory, platform, "bin/" + CODE_MODE_HOST_NAME + suffix);
        requireRuntimeExecutable(directory, platform, "codex-path/rg" + suffix);
        if ("win32".equals(platform.os())) {
            requireRegularFile(directory, "codex-resources/codex-command-runner.exe");
            requireRegularFile(directory, "codex-resources/codex-windows-sandbox-setup.exe");
        }
    }

    private static void requireRuntimeExecutable(
            Path directory,
            PlatformAsset platform,
            String relativePath) throws IOException {
        Path file = requireRegularFile(directory, relativePath);
        if (!"win32".equals(platform.os()) && !Files.isExecutable(file)) {
            throw new IOException("Codex package is incomplete; not executable: " + relativePath);
        }
    }

    private static Path requireRegularFile(Path directory, String relativePath) throws IOException {
        Path file = safeResolve(directory, relativePath);
        if (!Files.isRegularFile(file)) {
            throw new IOException("Codex package is incomplete; missing " + relativePath);
        }
        return file;
    }

    private static Path safeResolve(Path root, String relativePath) throws IOException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(relativePath).normalize();
        if (!resolved.startsWith(normalizedRoot)) {
            throw new IOException("Archive entry escapes the installation directory: " + relativePath);
        }
        return resolved;
    }

    private static Path safeResolveUnchecked(Path root, String relativePath) {
        try {
            return safeResolve(root, relativePath);
        } catch (IOException error) {
            throw new IllegalArgumentException(error.getMessage(), error);
        }
    }

    private static void extractPackageTarGz(Path archive, Path destination) throws IOException {
        byte[] header = new byte[TAR_BLOCK_SIZE];
        try (InputStream input = new GZIPInputStream(
                new BufferedInputStream(Files.newInputStream(archive)))) {
            while (true) {
                int headerBytes = readBlock(input, header);
                if (headerBytes == 0) {
                    break;
                }
                if (headerBytes != TAR_BLOCK_SIZE) {
                    throw new EOFException("Truncated TAR header");
                }
                if (isZeroBlock(header)) {
                    break;
                }
                String name = tarString(header, 0, 100);
                String prefix = tarString(header, 345, 155);
                if (!prefix.isBlank()) {
                    name = prefix + "/" + name;
                }
                long mode = tarOctal(header, 100, 8);
                long size = tarOctal(header, 124, 12);
                int type = header[156] & 0xff;
                boolean regular = type == 0 || type == '0';
                boolean directory = type == '5';
                Path target = safeResolve(destination, name);
                if (directory) {
                    Files.createDirectories(target);
                    skipExact(input, size);
                } else if (regular) {
                    Files.createDirectories(target.getParent());
                    try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(target))) {
                        copyExact(input, output, size);
                    }
                    if (!"win32".equals(normalizedOs()) && (mode & 0111) != 0) {
                        if (!target.toFile().setExecutable(true, true) && !Files.isExecutable(target)) {
                            throw new IOException("Unable to set executable permission on " + target);
                        }
                    }
                } else {
                    skipExact(input, size);
                }
                long padding = (TAR_BLOCK_SIZE - (size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE;
                skipExact(input, padding);
            }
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
                "layout", isPackageAsset(platform) ? "package" : "legacy-single-binary",
                "executable", platform.installedExecutableName(),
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
        if (version.isEmpty()) {
            return DEFAULT_VERSION;
        }
        if (version.equalsIgnoreCase("latest")) {
            return "latest";
        }
        if (version.startsWith("rust-v")) {
            version = version.substring("rust-v".length());
        } else if (version.startsWith("v")) {
            version = version.substring(1);
        }
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-.][0-9A-Za-z.-]+)?")) {
            throw new IllegalArgumentException("Invalid Codex version: " + value);
        }
        return version;
    }

    private static String normalizeReleaseTag(String tag) throws IOException {
        try {
            return normalizeRequestedVersion(tag);
        } catch (IllegalArgumentException error) {
            throw new IOException("Unexpected Codex release tag: " + tag, error);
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
            throw new CancellationException("Codex download was cancelled");
        }
    }

    private static String sanitizeUserAgentVersion(String version) {
        String value = version == null ? "unknown" : version.trim();
        return value.isEmpty() ? "unknown" : value.replaceAll("[^0-9A-Za-z._-]", "-");
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static int readBlock(InputStream input, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int read = input.read(buffer, offset, buffer.length - offset);
            if (read < 0) {
                break;
            }
            offset += read;
        }
        return offset;
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte value : block) {
            if (value != 0) {
                return false;
            }
        }
        return true;
    }

    private static String tarString(byte[] block, int offset, int length) {
        int end = offset;
        int limit = offset + length;
        while (end < limit && block[end] != 0) {
            end++;
        }
        return new String(block, offset, end - offset, StandardCharsets.UTF_8).trim();
    }

    private static long tarOctal(byte[] block, int offset, int length) throws IOException {
        String value = tarString(block, offset, length).replace("\u0000", "").trim();
        if (value.isEmpty()) {
            return 0;
        }
        try {
            return Long.parseLong(value, 8);
        } catch (NumberFormatException error) {
            throw new IOException("Invalid TAR size: " + value, error);
        }
    }

    private static void copyExact(InputStream input, OutputStream output, long count) throws IOException {
        byte[] buffer = new byte[COPY_BUFFER_SIZE];
        long remaining = count;
        while (remaining > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) {
                throw new EOFException("Truncated archive entry");
            }
            output.write(buffer, 0, read);
            remaining -= read;
        }
    }

    private static void skipExact(InputStream input, long count) throws IOException {
        long remaining = count;
        while (remaining > 0) {
            long skipped = input.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
                continue;
            }
            if (input.read() < 0) {
                throw new EOFException("Truncated archive entry");
            }
            remaining--;
        }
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

    // Package requirements and diagnostic log maintenance use the existing
    // release boundary policy, independently of installed runtime preference.
    private static int compareCapabilityVersions(String left, String right) {
        int[] a = numericVersion(left);
        int[] b = numericVersion(right);
        for (int index = 0; index < 3; index++) {
            int compared = Integer.compare(a[index], b[index]);
            if (compared != 0) {
                return compared;
            }
        }
        return Comparator.<String>naturalOrder().compare(left, right);
    }

    private static int[] numericVersion(String version) {
        String[] parts = version.split("[.-]", 4);
        int[] numbers = new int[3];
        for (int index = 0; index < numbers.length && index < parts.length; index++) {
            try {
                numbers[index] = Integer.parseInt(parts[index]);
            } catch (NumberFormatException ignored) {
                numbers[index] = 0;
            }
        }
        return numbers;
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
