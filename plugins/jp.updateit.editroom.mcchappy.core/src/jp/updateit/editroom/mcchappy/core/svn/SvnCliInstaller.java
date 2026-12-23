package jp.updateit.editroom.mcchappy.core.svn;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipInputStream;

/** A per-user native client. Never installs into Eclipse, invokes a shell or searches PATH. */
public final class SvnCliInstaller {
    public static final String VERSION = "1.15.0";
    public static final String PROVIDER_URL = "https://www.visualsvn.com/downloads/";
    private static final long MAX_DOWNLOAD = 32L * 1024 * 1024, MAX_EXTRACTED = 256L * 1024 * 1024;
    private final Path root;
    private final String os, arch;

    public SvnCliInstaller(Path root, String os, String arch) {
        this.root = root.toAbsolutePath().normalize(); this.os = os; this.arch = arch;
    }
    public boolean supported() { return "win32".equals(os) && Set.of("x86_64", "aarch64").contains(arch); }
    public URI downloadUri() {
        if (!supported()) throw new IllegalStateException("Automatic SVN download is available for Windows x64 and ARM64 only");
        return URI.create("https://www.visualsvn.com/files/Apache-Subversion-" + VERSION + "-"
                + (arch.equals("aarch64") ? "ARM64" : "x64") + ".zip");
    }
    public String expectedChecksum() {
        downloadUri();
        return arch.equals("aarch64") ? "65bf60ed3d01e55912cab14a1f60a373a7689edf73023c071b3fb587871033d4"
                : "98bb798dd6c70cc875b9bdacd600594351cf88f0a39a831a5055df061c871bb5";
    }
    public synchronized Path executable() throws IOException {
        checkLinks(root);
        Path active = root.resolve("active-" + os + "-" + arch);
        if (!Files.isRegularFile(active, LinkOption.NOFOLLOW_LINKS)) return null;
        if (Files.size(active) > 256) throw new IOException("Invalid SVN runtime selection");
        String name = Files.readString(active).strip();
        if (!name.matches("[A-Za-z0-9_-]+") || name.startsWith("-")) throw new IOException("Invalid SVN runtime selection");
        Path installed = root.resolve(name);
        checkLinks(installed);
        Path inventory = installed.resolve("checksums");
        checkLinks(inventory);
        if (!Files.isRegularFile(inventory) || Files.size(inventory) > 1024 * 1024) throw new IOException("SVN runtime manifest is missing");
        boolean hasExecutable = false;
        for (String line : Files.readAllLines(inventory)) {
            if (line.length() < 67 || !line.substring(0, 64).matches("[a-f0-9]{64}") || !line.startsWith("  ", 64))
                throw new IOException("Invalid SVN runtime manifest");
            String relative = line.substring(66);
            Path file = safePath(installed, relative);
            checkLinks(file);
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_EXTRACTED || !hash(Files.readAllBytes(file)).equals(line.substring(0, 64)))
                throw new IOException("SVN runtime checksum mismatch: " + relative);
            hasExecutable |= relative.equals("bin/svn.exe");
        }
        if (!hasExecutable) throw new IOException("SVN executable is missing from runtime manifest");
        return installed.resolve("bin/svn.exe");
    }
    @SuppressWarnings("try") // Cancellation must close a stalled response body before leaving the resource scope.
    public synchronized void install(SvnManagedBackend.Progress progress) throws Exception {
        URI uri = downloadUri();
        checkLinks(root); Files.createDirectories(root);
        Path archive = Files.createTempFile(root, "svn-download-", ".zip");
        try {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(3)).GET().build();
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
                    .followRedirects(HttpClient.Redirect.NEVER).build()) {
                var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
                try {
                    while (!pending.isDone()) {
                        checkCancelled(progress);
                        try { pending.get(100, java.util.concurrent.TimeUnit.MILLISECONDS); }
                        catch (java.util.concurrent.TimeoutException waiting) { /* Keep cancellation responsive. */ }
                    }
                    var response = pending.get();
                    try (var in = response.body(); var out = Files.newOutputStream(archive)) {
                        if (response.statusCode() != 200) throw new IOException("SVN download failed: HTTP " + response.statusCode());
                        long total = response.headers().firstValueAsLong("Content-Length").orElse(-1);
                        if (total > MAX_DOWNLOAD) throw new IOException("SVN download exceeds size limit");
                        var transfer = new java.util.concurrent.FutureTask<Void>(() -> {
                            long count = 0; byte[] buffer = new byte[8192]; int n;
                            while ((n = in.read(buffer)) != -1) {
                                checkCancelled(progress); count += n;
                                if (count > MAX_DOWNLOAD) throw new IOException("SVN download exceeds size limit");
                                out.write(buffer, 0, n); progress.update("Downloading from " + uri.getHost(), count, total);
                            }
                            return null;
                        });
                        Thread worker = Thread.ofVirtual().start(transfer);
                        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
                        try {
                            while (true) {
                                checkCancelled(progress);
                                if (System.nanoTime() > deadline) throw new IOException("SVN download timed out");
                                try { transfer.get(100, java.util.concurrent.TimeUnit.MILLISECONDS); break; }
                                catch (java.util.concurrent.TimeoutException waiting) { /* Includes stalled response bodies. */ }
                            }
                        } finally {
                            if (!transfer.isDone()) {
                                transfer.cancel(true); in.close(); worker.interrupt(); worker.join();
                            }
                        }
                    }
                } finally { pending.cancel(true); }
            }
            installArchive(archive, progress);
        } finally { Files.deleteIfExists(archive); }
    }
    /** Also used to verify downloaded artifacts in offline tests. Only the pinned vendor archive is accepted. */
    public synchronized void installArchive(Path archive, SvnManagedBackend.Progress progress) throws IOException {
        checkCancelled(progress);
        if (Files.size(archive) > MAX_DOWNLOAD || !hash(Files.readAllBytes(archive)).equals(expectedChecksum()))
            throw new IOException("SVN archive checksum mismatch");
        checkLinks(root); Files.createDirectories(root);
        Path stage = Files.createTempDirectory(root, "svn-" + VERSION.replace('.', '_') + "-" + os + "-" + arch + "-");
        boolean promoted = false;
        try {
            List<String> inventory = new ArrayList<>(); Set<Path> seen = new HashSet<>();
            long expanded = 0; int entries = 0;
            try (var zip = new ZipInputStream(Files.newInputStream(archive), StandardCharsets.UTF_8)) {
                java.util.zip.ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    checkCancelled(progress);
                    if (++entries > 2048) throw new IOException("Too many SVN archive entries");
                    // VisualSVN's official ZIP uses Windows separators, including on Unix readers.
                    String name = entry.getName().replace('\\', '/');
                    Path file = safePath(stage, name);
                    if (!seen.add(file)) throw new IOException("Duplicate SVN archive path");
                    if (entry.isDirectory()) { Files.createDirectories(file); continue; }
                    // Ship the client and its libraries/licenses only, not server/admin executables.
                    boolean keep = !name.toLowerCase(Locale.ROOT).endsWith(".exe") || name.equals("bin/svn.exe");
                    Files.createDirectories(file.getParent());
                    try (var out = keep ? Files.newOutputStream(file, StandardOpenOption.CREATE_NEW) : java.io.OutputStream.nullOutputStream()) {
                        byte[] buffer = new byte[8192]; int n;
                        while ((n = zip.read(buffer)) != -1) {
                            checkCancelled(progress); expanded += n;
                            if (expanded > MAX_EXTRACTED) throw new IOException("SVN archive exceeds expanded size limit");
                            out.write(buffer, 0, n);
                        }
                    }
                    if (keep) inventory.add(hash(Files.readAllBytes(file)) + "  " + name);
                }
            }
            if (!Files.isRegularFile(stage.resolve("bin/svn.exe"))) throw new IOException("SVN archive does not contain bin/svn.exe");
            Files.write(stage.resolve("checksums"), inventory, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            checkCancelled(progress);
            Path pointer = Files.createTempFile(root, "active-", ".tmp");
            try {
                Files.writeString(pointer, stage.getFileName().toString());
                Files.move(pointer, root.resolve("active-" + os + "-" + arch), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                promoted = true;
            } finally { Files.deleteIfExists(pointer); }
            progress.update("SVN " + VERSION + " installed", 1, 1);
        } finally {
            if (!promoted) try (var files = Files.walk(stage)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }
    private static Path safePath(Path root, String name) throws IOException {
        if (name.isEmpty() || name.startsWith("/") || name.contains(":") || name.contains("\\")
                || Arrays.asList(name.split("/")).contains("..") || name.chars().anyMatch(c -> c < 32))
            throw new IOException("Unsafe SVN archive path");
        Path path = root.resolve(name).normalize();
        if (!path.startsWith(root) || path.equals(root)) throw new IOException("Unsafe SVN archive path");
        return path;
    }
    private static void checkLinks(Path file) throws IOException {
        for (Path p = file; p != null; p = p.getParent()) if (Files.isSymbolicLink(p)) throw new IOException("SVN runtime path contains a symbolic link");
    }
    private static String hash(byte[] bytes) throws IOException {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }
    private static void checkCancelled(SvnManagedBackend.Progress progress) {
        if (progress.cancelled() || Thread.currentThread().isInterrupted()) throw new CancellationException("SVN download cancelled");
    }
}
