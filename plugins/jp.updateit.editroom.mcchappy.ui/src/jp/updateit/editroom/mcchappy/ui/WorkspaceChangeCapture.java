package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Records the actual bytes at the two boundaries of a request, independently of
 * Git, SVN or the tools used by Codex. Call capture before sending turn/start.
 * This class neither changes files nor consults the current files when a saved
 * Result is later displayed. A comparison proves a change during this window;
 * it does not, by itself, identify which concurrent process wrote that change.
 */
final class WorkspaceChangeCapture {
    private static final Set<String> METADATA = Set.of(".git", ".svn", ".hg", ".metadata");
    // Conventional build-output folders directly under a selected project.
    // A build regenerates thousands of these files without any Codex edit;
    // listing them would bury the request's actual changes. Eclipse-derived
    // folders at any depth are supplied separately by the caller.
    private static final Set<String> BUILD_OUTPUT = Set.of(
            "bin", "build", "dist", "out", "target", "node_modules", ".gradle");
    private static final Set<Path> ACTIVE_STORAGE = ConcurrentHashMap.newKeySet();
    // A total hash-byte quota is unsuitable for large workspaces: unrelated
    // archives and build outputs can exhaust it before a small source file is
    // captured. Hashing is still bounded by maxMillis/maxFiles and only files
    // within the separate, bounded temporary-byte budget retain comparison text.
    // Keep maxHashBytes in Limits for callers requiring an explicit stricter cap.
    static final long MIB = 1024L * 1024;
    static final int DEFAULT_SPOOL_MIB = 512;
    static final int MIN_SPOOL_MIB = 16;
    static final int MAX_SPOOL_MIB = 4096;
    /** Source-like files are kept as text regardless of their bytes (a gentleman's agreement). */
    static final String DEFAULT_TEXT_EXTENSIONS = String.join("\n",
            "java kt kts scala groovy", "py js jsx mjs cjs ts tsx", "c h cc cpp cxx hpp hh",
            "cs go rs rb php swift m mm", "sh bash zsh sql", "html htm css scss less",
            "xml json yaml yml toml ini properties gradle", "md txt csv");
    /** Extensions whose contents are never spooled; hashing still detects changes. */
    private static final Set<String> KNOWN_BINARY_EXTENSIONS = Set.of("png", "jpg", "jpeg", "gif", "bmp",
            "ico", "webp", "tif", "tiff", "psd", "jar", "war", "ear", "zip", "gz", "tgz", "bz2", "xz", "7z",
            "rar", "class", "pyc", "so", "dll", "dylib", "exe", "bin", "dat", "o", "a", "lib", "obj",
            "woff", "woff2", "ttf", "otf", "eot", "mp3", "mp4", "mov", "avi", "wav", "ogg", "iso", "dmg",
            "db", "sqlite", "keystore", "jks", "pdf");
    static final String BINARY_NOTE = "Binary contents cannot be compared as text.";
    private static final Set<String> DEFAULT_TEXT_EXTENSION_SET = parseTextExtensions(DEFAULT_TEXT_EXTENSIONS);
    private static final Limits DEFAULT_LIMITS = new Limits(
            200_000, Long.MAX_VALUE, 30_000, DEFAULT_SPOOL_MIB * MIB, 2L * MIB,
            StorageMode.MEMORY, DEFAULT_TEXT_EXTENSION_SET);

    /** Where the request's original bytes are spooled; both modes share the same budget policy. */
    enum StorageMode {
        MEMORY, DISK;

        static StorageMode parse(String value) {
            return "disk".equalsIgnoreCase(value == null ? "" : value.trim()) ? DISK : MEMORY;
        }
    }

    record Limits(int maxFiles, long maxHashBytes, long maxMillis,
            long maxSpoolBytes, long maxFileTextBytes, StorageMode storageMode, Set<String> textExtensions) {
        Limits {
            if (maxFiles < 0 || maxHashBytes < 0 || maxMillis < 0
                    || maxSpoolBytes < 0 || maxFileTextBytes < 0) {
                throw new IllegalArgumentException("Capture limits must not be negative");
            }
            Objects.requireNonNull(storageMode, "storageMode");
            textExtensions = Set.copyOf(Objects.requireNonNull(textExtensions, "textExtensions"));
        }

        Limits(int maxFiles, long maxHashBytes, long maxMillis, long maxSpoolBytes, long maxFileTextBytes) {
            this(maxFiles, maxHashBytes, maxMillis, maxSpoolBytes, maxFileTextBytes,
                    StorageMode.MEMORY, DEFAULT_TEXT_EXTENSION_SET);
        }
    }

    /**
     * Builds limits from user preferences. Out-of-range sizes are clamped,
     * and a non-positive size falls back to the default.
     */
    static Limits limits(int spoolMebibytes, StorageMode mode, String textExtensions) {
        long mib = spoolMebibytes <= 0 ? DEFAULT_SPOOL_MIB
                : Math.max(MIN_SPOOL_MIB, Math.min(MAX_SPOOL_MIB, spoolMebibytes));
        return new Limits(DEFAULT_LIMITS.maxFiles(), DEFAULT_LIMITS.maxHashBytes(), DEFAULT_LIMITS.maxMillis(),
                mib * MIB, DEFAULT_LIMITS.maxFileTextBytes(), mode, parseTextExtensions(textExtensions));
    }

    /** Accepts whitespace, comma or semicolon separators, with or without leading "*." or ".". */
    static Set<String> parseTextExtensions(String value) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (value == null) return Set.of();
        for (String token : value.trim().split("[\\s,;]+")) {
            String extension = token;
            while (extension.startsWith("*") || extension.startsWith(".")) extension = extension.substring(1);
            extension = extension.toLowerCase(java.util.Locale.ROOT);
            if (!extension.isEmpty() && extension.length() <= 32 && extension.matches("[a-z0-9_+#-]+")) {
                result.add(extension);
            }
        }
        return Set.copyOf(result);
    }

    private static String extensionOf(Path path) {
        Path name = path.getFileName();
        if (name == null) return "";
        String text = name.toString();
        int dot = text.lastIndexOf('.');
        return dot < 0 || dot == text.length() - 1 ? "" : text.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    record Change(Path path, String kind, String before, String after, boolean available, String note) { }

    record Result(List<Change> changes, boolean complete, String diagnostic) {
        Result { changes = List.copyOf(changes); }
    }

    record Completion(boolean complete, String diagnostic) { }

    /**
     * One request boundary. Raw, immutable bytes live in private temporary
     * storage; unchanged project text never occupies the comparison heap.
     * finish consumes this snapshot, and close also handles an unstarted turn.
     */
    static final class Snapshot implements AutoCloseable {
        private final List<Path> roots;
        private final Function<Path, Charset> charsetResolver;
        private final Limits limits;
        private final Scan baseline;
        private final Storage storage;
        private final Set<Path> excluded;
        private java.util.function.Predicate<Path> patterns;
        private boolean closed;
        private String cleanupDiagnostic;

        private Snapshot(List<Path> roots, Function<Path, Charset> charsetResolver,
                Limits limits, Scan baseline, Storage storage, Set<Path> excluded) {
            this.roots = List.copyOf(roots);
            this.excluded = Set.copyOf(excluded);
            this.charsetResolver = charsetResolver;
            this.limits = limits;
            this.baseline = baseline;
            this.storage = storage;
        }

        Result finish() {
            return finish(Set.of());
        }

        Result finish(Set<Path> reportedPaths) {
            ArrayList<Change> changes = new ArrayList<>();
            Completion completion = finish(reportedPaths, changes::add);
            return new Result(changes, completion.complete(), completion.diagnostic());
        }

        /**
         * Production consumes each decoded pair before the next is loaded.
         * The receiver must persist it synchronously instead of retaining the
         * whole request. The collector overload is only for small callers.
         * A reported edit also retains proven equal/reverted endpoints, but
         * reported paths never expand the selected filesystem scope.
         */
        synchronized Completion finish(Set<Path> reportedPaths, Consumer<Change> receiver) {
            Objects.requireNonNull(receiver, "receiver");
            if (closed) throw new IllegalStateException("This request snapshot has already been closed.");
            Completion completion;
            try {
                completion = finishOpen(reportedPaths, receiver);
            } finally {
                close();
            }
            return cleanupDiagnostic == null ? completion : new Completion(false,
                    joinNotes(completion.diagnostic(), cleanupDiagnostic));
        }

        private Completion finishOpen(Set<Path> reportedPaths, Consumer<Change> receiver) {
            ArrayList<String> initialProblems = new ArrayList<>();
            BlobStore finalBytes = null;
            if (storage != null) {
                try { finalBytes = storage.openAfter(limits); }
                catch (IOException | RuntimeException failure) {
                    initialProblems.add("Temporary storage for the final file contents could not be opened.");
                }
            }
            Scan after = scan(roots, charsetResolver, limits, initialProblems, finalBytes, baseline, excluded, patterns);
            LinkedHashSet<Path> paths = new LinkedHashSet<>(baseline.entries().keySet());
            paths.addAll(after.entries().keySet());
            LinkedHashSet<Path> reported = new LinkedHashSet<>();
            if (reportedPaths != null) for (Path path : reportedPaths) {
                if (path == null || !path.isAbsolute()) continue;
                Path normalized = path.normalize();
                // Build output is outside the comparison; the server's own
                // fileChange record still lists an explicit edit there.
                if (insideCapturedRoots(normalized, roots)
                        && (patterns == null ? !isBuildOutput(normalized, roots, excluded) : excluded.stream().noneMatch(normalized::startsWith))
                        && (patterns == null || !patterns.test(normalized))) reported.add(normalized);
            }
            paths.addAll(reported);
            boolean unclassified = false;
            for (Path path : paths.stream().sorted(Comparator.comparing(Path::toString)).toList()) {
                Entry beforeEntry = baseline.entries().get(path);
                Entry afterEntry = after.entries().get(path);
                if (beforeEntry == null && baseline.directories().contains(path)) beforeEntry = directoryEntry();
                if (afterEntry == null && after.directories().contains(path)) afterEntry = directoryEntry();
                if ((beforeEntry == null || "directory".equals(beforeEntry.type()))
                        && (afterEntry == null || "directory".equals(afterEntry.type()))
                        && (beforeEntry != null || afterEntry != null)) continue;
                if (beforeEntry == null && afterEntry == null) {
                    if (baseline.knowsAbsence(path) && after.knowsAbsence(path)) {
                        receiver.accept(new Change(path, "update", "", "", true,
                                "No net file change; the reported edit left the path absent at both request boundaries."));
                    } else unclassified = true;
                } else if (beforeEntry == null) {
                    if (baseline.knowsAbsence(path)) receiver.accept(change(path, "add", null, afterEntry));
                    else unclassified = true;
                } else if (afterEntry == null) {
                    if (after.knowsAbsence(path)) receiver.accept(change(path, "delete", beforeEntry, null));
                    else unclassified = true;
                } else if (beforeEntry.provesDifferent(afterEntry)) {
                    receiver.accept(change(path, "update", beforeEntry, afterEntry));
                } else if (reported.contains(path) && beforeEntry.provesSame(afterEntry)) {
                    Text decoded = decode(beforeEntry);
                    if (!decoded.available()) decoded = decode(afterEntry);
                    String text = decoded.value();
                    String note = "No net content change; the reported edit was reverted during this request.";
                    if (!decoded.available()) note = joinNotes(note, decoded.note());
                    receiver.accept(new Change(path, "update", text, text, decoded.available(), note));
                }
            }
            boolean complete = baseline.complete() && after.complete() && !unclassified;
            String diagnostic = complete ? null : joinNotes(
                    baseline.complete() ? null : "Before capture: " + baseline.diagnostic(),
                    after.complete() ? null : "After capture: " + after.diagnostic());
            if (unclassified) diagnostic = joinNotes(diagnostic,
                    "Some paths could not be classified because a containing subtree was not inspected.");
            return new Completion(complete, diagnostic);
        }

        Path storageDirectory() { return storage == null ? null : storage.directory; }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            if (storage != null) cleanupDiagnostic = storage.close();
        }
    }

    private record StoredBytes(BlobStore store, long offset, int length, Charset charset) { }

    private record Entry(String type, long size, byte[] digest, StoredBytes bytes, String note) {
        boolean provesSame(Entry other) {
            return type.equals(other.type) && digest != null && other.digest != null
                    && Arrays.equals(digest, other.digest);
        }
        boolean provesDifferent(Entry other) {
            if (!type.equals(other.type)) return true;
            if (digest != null && other.digest != null) return !Arrays.equals(digest, other.digest);
            // An unreadable file is present, never an absent file. A changed
            // known length still proves a change when hashing was unavailable.
            return size >= 0 && other.size >= 0 && size != other.size;
        }
    }

    private record Scan(List<Path> roots, Map<Path, Entry> entries, Set<Path> directories, Set<Path> unknown,
            boolean complete, String diagnostic) {
        Scan {
            roots = List.copyOf(roots);
            entries = Map.copyOf(entries);
            directories = Set.copyOf(directories);
            unknown = Set.copyOf(unknown);
        }
        boolean knowsAbsence(Path path) {
            return insideCapturedRoots(path, roots)
                    && unknown.stream().noneMatch(path::startsWith);
        }
    }

    /**
     * Two append-only raw-byte sinks, one for each request boundary. Each
     * endpoint has a separate bound; memory and disk sinks share the policy.
     */
    private static final class Storage {
        /** Null in memory mode, which has no private directory. */
        final Path directory;
        final BlobStore before;
        BlobStore after;

        private Storage(Path directory, BlobStore before) {
            this.directory = directory;
            this.before = before;
        }

        static Storage open(Limits limits) throws IOException {
            if (limits.storageMode() == StorageMode.MEMORY) {
                return new Storage(null, new MemoryBlobStore(limits.maxSpoolBytes()));
            }
            Path created;
            try {
                created = Files.createTempDirectory("codex-request-snapshot-",
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } catch (UnsupportedOperationException unsupported) {
                // Windows uses the current user's temporary directory ACLs.
                created = Files.createTempDirectory("codex-request-snapshot-");
            }
            Path directory = created;
            boolean ready = false;
            try {
                directory = created.toRealPath();
                ACTIVE_STORAGE.add(directory);
                Storage storage = new Storage(directory,
                        new DiskBlobStore(directory.resolve("before.bytes"), limits.maxSpoolBytes()));
                ready = true;
                return storage;
            } finally {
                if (!ready) {
                    Files.deleteIfExists(directory.resolve("before.bytes"));
                    Files.deleteIfExists(directory);
                    ACTIVE_STORAGE.remove(directory);
                }
            }
        }

        BlobStore openAfter(Limits limits) throws IOException {
            after = directory == null
                    ? new MemoryBlobStore(limits.maxSpoolBytes())
                    : new DiskBlobStore(directory.resolve("after.bytes"), limits.maxSpoolBytes());
            return after;
        }

        String close() {
            boolean clean = true;
            try { before.close(); }
            catch (IOException | RuntimeException failure) { clean = false; }
            if (after != null) {
                try { after.close(); }
                catch (IOException | RuntimeException failure) { clean = false; }
            }
            if (directory == null) return clean ? null : "Some temporary request snapshot storage could not be released.";
            for (Path file : List.of(directory.resolve("before.bytes"), directory.resolve("after.bytes"), directory)) {
                try { Files.deleteIfExists(file); }
                catch (IOException | RuntimeException failure) { clean = false; }
            }
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) ACTIVE_STORAGE.remove(directory);
            return clean ? null : "Some temporary request snapshot files could not be removed.";
        }
    }

    /**
     * Append-only sink with rollback. Bytes past {@code size} are never read,
     * so a failed partial write needs no cleanup beyond disabling the sink.
     */
    private abstract static class BlobStore {
        final long limit;
        long size;
        boolean writable = true;

        BlobStore(long limit) { this.limit = limit; }

        /**
         * Source-like text may use the whole budget. Other files stop at 75%,
         * so a large unchanged asset cannot starve a small source edit.
         */
        boolean canAppend(long count, boolean text) {
            if (!writable || count < 0) return false;
            long room = text ? limit - size : (limit - limit / 4) - size;
            return count <= room;
        }

        void append(byte[] bytes, int count) throws IOException {
            if (!canAppend(count, true)) throw new IOException("Temporary snapshot byte limit exceeded");
            try {
                writeAt(size, bytes, count);
                size += count;
            } catch (IOException failure) {
                writable = false;
                throw failure;
            }
        }

        void rollback(long checkpoint) {
            if (size == checkpoint) return;
            try {
                truncate(checkpoint);
                size = checkpoint;
            } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                // Memory mode under heap pressure: disable this sink instead of failing the capture.
                writable = false;
            }
        }

        byte[] read(long offset, int length) throws IOException {
            if (offset < 0 || length < 0 || offset > size - length) throw new IOException("Invalid snapshot byte range");
            byte[] result = new byte[length];
            readAt(offset, result);
            return result;
        }

        abstract void writeAt(long position, byte[] bytes, int count) throws IOException;
        abstract void readAt(long position, byte[] target) throws IOException;
        abstract void truncate(long newSize) throws IOException;
        abstract void close() throws IOException;
    }

    /** Spool in a private temporary file: heap use stays flat for large budgets. */
    private static final class DiskBlobStore extends BlobStore {
        final FileChannel channel;

        DiskBlobStore(Path file, long limit) throws IOException {
            super(limit);
            Set<StandardOpenOption> options = Set.of(StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.READ, StandardOpenOption.WRITE);
            if (Files.getFileAttributeView(file.getParent(),
                    java.nio.file.attribute.PosixFileAttributeView.class) != null) {
                channel = FileChannel.open(file, options,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            } else channel = FileChannel.open(file, options);
        }

        @Override void writeAt(long position, byte[] bytes, int count) throws IOException {
            ByteBuffer buffer = ByteBuffer.wrap(bytes, 0, count);
            long at = position;
            while (buffer.hasRemaining()) {
                int written = channel.write(buffer, at);
                if (written <= 0) throw new IOException("Temporary snapshot write made no progress");
                at += written;
            }
        }

        @Override void readAt(long position, byte[] target) throws IOException {
            ByteBuffer buffer = ByteBuffer.wrap(target);
            long at = position;
            while (buffer.hasRemaining()) {
                int count = channel.read(buffer, at);
                if (count <= 0) throw new IOException("Saved request contents are incomplete");
                at += count;
            }
        }

        @Override void truncate(long newSize) throws IOException { channel.truncate(newSize); }

        @Override void close() throws IOException { channel.close(); }
    }

    /** Spool in heap chunks, allocated only as data arrives and freed on close. */
    private static final class MemoryBlobStore extends BlobStore {
        static final int CHUNK = 1024 * 1024;
        private final ArrayList<byte[]> chunks = new ArrayList<>();

        MemoryBlobStore(long limit) { super(limit); }

        @Override void writeAt(long position, byte[] bytes, int count) throws IOException {
            int copied = 0;
            long at = position;
            try {
                while (copied < count) {
                    int index = (int) (at / CHUNK);
                    int offset = (int) (at % CHUNK);
                    while (chunks.size() <= index) chunks.add(new byte[CHUNK]);
                    int length = Math.min(count - copied, CHUNK - offset);
                    System.arraycopy(bytes, copied, chunks.get(index), offset, length);
                    copied += length;
                    at += length;
                }
            } catch (OutOfMemoryError error) {
                throw new IOException("Not enough memory for temporary snapshot storage.", error);
            }
        }

        @Override void readAt(long position, byte[] target) {
            int copied = 0;
            long at = position;
            while (copied < target.length) {
                int offset = (int) (at % CHUNK);
                int length = Math.min(target.length - copied, CHUNK - offset);
                System.arraycopy(chunks.get((int) (at / CHUNK)), offset, target, copied, length);
                copied += length;
                at += length;
            }
        }

        @Override void truncate(long newSize) {
            int keep = (int) ((newSize + CHUNK - 1) / CHUNK);
            if (chunks.size() > keep) chunks.subList(keep, chunks.size()).clear();
        }

        @Override void close() { chunks.clear(); }
    }

    private static final class ScanState {
        final List<Path> roots;
        final Function<Path, Charset> charsetResolver;
        final Limits limits;
        final BlobStore bytes;
        final Scan baseline;
        final long startNanos = System.nanoTime();
        final LinkedHashMap<Path, Entry> entries = new LinkedHashMap<>();
        final LinkedHashSet<Path> directories = new LinkedHashSet<>();
        final LinkedHashSet<Path> unknown = new LinkedHashSet<>();
        final ArrayList<String> problems = new ArrayList<>();
        int problemCount;
        int visitedFiles;
        long hashedBytes;
        boolean aborted;

        ScanState(List<Path> roots, Function<Path, Charset> charsetResolver, Limits limits,
                BlobStore bytes, Scan baseline) {
            this.roots = roots;
            this.charsetResolver = charsetResolver;
            this.limits = limits;
            this.bytes = bytes;
            this.baseline = baseline;
        }

        void problem(String message) {
            problemCount++;
            if (problems.size() < 8) problems.add(message);
        }

        boolean expired() {
            if (aborted) return true;
            if (Thread.currentThread().isInterrupted()) {
                problem("File capture was interrupted.");
                aborted = true;
            } else if (System.nanoTime() - startNanos >= TimeUnit.MILLISECONDS.toNanos(limits.maxMillis())) {
                problem("File capture reached its time limit.");
                aborted = true;
            }
            return aborted;
        }

        boolean admitFile() {
            if (expired()) return false;
            if (visitedFiles >= limits.maxFiles()) {
                problem("File capture reached its file-count limit.");
                aborted = true;
                return false;
            }
            visitedFiles++;
            return true;
        }

        boolean admitDirectory(Path path) {
            if (expired()) return false;
            if (directories.size() >= limits.maxFiles()) {
                problem("File capture reached its directory-count limit.");
                aborted = true;
                return false;
            }
            directories.add(path);
            return true;
        }

        Scan result() {
            String diagnostic = problemCount == 0 ? null : String.join(" ", problems)
                    + (problemCount > problems.size() ? " Additional omissions: " + (problemCount - problems.size()) + "." : "");
            return new Scan(roots, entries, directories, unknown, problemCount == 0, diagnostic);
        }
    }

    private WorkspaceChangeCapture() { }

    static Limits defaultLimits() { return DEFAULT_LIMITS; }

    static Snapshot capture(List<Path> roots, Function<Path, Charset> charsetResolver) {
        return capture(roots, charsetResolver, DEFAULT_LIMITS);
    }

    static Snapshot capture(List<Path> roots, Function<Path, Charset> charsetResolver, Limits limits) {
        return capture(roots, charsetResolver, limits, Set.of());
    }

    /**
     * derivedDirectories are build-output folders (Eclipse derived resources)
     * whose contents are neither compared nor listed as request changes.
     */
    static Snapshot capture(List<Path> roots, Function<Path, Charset> charsetResolver, Limits limits,
            Set<Path> derivedDirectories) {
        return capture(roots, charsetResolver, limits, derivedDirectories, null);
    }

    static Snapshot capture(List<Path> roots, Function<Path, Charset> charsetResolver, Limits limits,
            Set<Path> derivedDirectories, java.util.function.Predicate<Path> patterns) {
        Objects.requireNonNull(roots, "roots");
        Objects.requireNonNull(limits, "limits");
        Function<Path, Charset> resolver = charsetResolver == null ? ignored -> StandardCharsets.UTF_8 : charsetResolver;
        ArrayList<String> problems = new ArrayList<>();
        LinkedHashSet<Path> candidates = new LinkedHashSet<>();
        for (Path root : roots) {
            if (root == null) {
                problems.add("A selected project has no filesystem location.");
                continue;
            }
            try {
                candidates.add(canonicalLocation(root));
            } catch (IOException | RuntimeException failure) {
                // Retain this boundary so an inaccessible root is visibly
                // incomplete, rather than disappearing from the selection.
                candidates.add(root.toAbsolutePath().normalize());
                problems.add("Cannot resolve selected project: " + root + ".");
            }
        }
        ArrayList<Path> selected = new ArrayList<>();
        for (Path root : candidates.stream().sorted(Comparator.comparingInt(Path::getNameCount)
                .thenComparing(Path::toString)).toList()) {
            if (selected.stream().noneMatch(root::startsWith)) selected.add(root);
        }
        LinkedHashSet<Path> excluded = new LinkedHashSet<>();
        if (derivedDirectories != null) for (Path directory : derivedDirectories) {
            if (directory == null) continue;
            try { excluded.add(canonicalLocation(directory)); }
            catch (IOException | RuntimeException ignored) { excluded.add(directory.toAbsolutePath().normalize()); }
        }
        Storage storage = null;
        try { storage = Storage.open(limits); }
        catch (IOException | RuntimeException failure) {
            problems.add("Private temporary storage for the request's original file contents could not be created.");
        }
        boolean transferred = false;
        try {
            Scan before = scan(selected, resolver, limits, problems, storage == null ? null : storage.before, null, excluded, patterns);
            Snapshot snapshot = new Snapshot(selected, resolver, limits, before, storage, excluded);
            snapshot.patterns = patterns;
            transferred = true;
            return snapshot;
        } finally {
            if (!transferred && storage != null) storage.close();
        }
    }

    private static Path canonicalLocation(Path path) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        Path ancestor = normalized;
        while (ancestor != null) {
            try {
                Path real = ancestor.toRealPath();
                return real.resolve(ancestor.relativize(normalized)).normalize();
            } catch (NoSuchFileException missing) {
                ancestor = ancestor.getParent();
            }
        }
        return normalized;
    }

    private static Scan scan(List<Path> roots, Function<Path, Charset> resolver,
            Limits limits, List<String> initialProblems, BlobStore bytes, Scan baseline, Set<Path> excluded, java.util.function.Predicate<Path> patterns) {
        ScanState state = new ScanState(roots, resolver, limits, bytes, baseline);
        initialProblems.forEach(state::problem);
        for (int index = 0; index < roots.size(); index++) {
            Path root = roots.get(index);
            if (state.expired()) {
                state.unknown.addAll(roots.subList(index, roots.size()));
                break;
            }
            try {
                BasicFileAttributes attributes = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isDirectory()) {
                    state.unknown.add(root);
                    state.problem("Selected project is not a directory: " + root + ".");
                    continue;
                }
                if (!root.toRealPath().equals(root)) {
                    state.unknown.add(root);
                    state.problem("Selected project location was replaced by a symbolic link: " + root + ".");
                    continue;
                }
                Files.walkFileTree(root, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
                        if (isMetadata(directory) || isCaptureStorage(directory)
                                || (patterns == null ? isBuildOutputDirectory(directory, roots, excluded) : excluded.contains(directory) || patterns.test(directory))) return FileVisitResult.SKIP_SUBTREE;
                        if (!state.admitDirectory(directory)) return FileVisitResult.TERMINATE;
                        try {
                            if (!directory.toRealPath().equals(directory)) {
                                state.unknown.add(directory);
                                state.problem("A directory location changed during capture: " + directory + ".");
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        } catch (IOException | RuntimeException failure) {
                            state.unknown.add(directory);
                            state.problem("Cannot resolve directory during capture: " + directory + ".");
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
                        if (isMetadata(path) || patterns != null && patterns.test(path)) return FileVisitResult.CONTINUE;
                        if (!state.admitFile()) return FileVisitResult.TERMINATE;
                        state.entries.put(path, readEntry(path, attrs, state));
                        return state.aborted ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path path, IOException failure) {
                        if (isMetadata(path) || patterns != null && patterns.test(path)) return FileVisitResult.CONTINUE;
                        if (!state.admitFile()) return FileVisitResult.TERMINATE;
                        state.unknown.add(path);
                        state.problem("Cannot inspect path: " + path + ".");
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path directory, IOException failure) {
                        if (failure != null) {
                            state.unknown.add(directory);
                            state.problem("Cannot finish listing directory: " + directory + ".");
                        }
                        return state.expired() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                    }
                });
            } catch (NoSuchFileException missing) {
                // A whole project may have been created/deleted in this turn.
                // Its absence is known; access and traversal errors are not.
            } catch (IOException | RuntimeException failure) {
                state.unknown.add(root);
                state.problem("Cannot inspect selected project: " + root + ".");
            }
            if (state.aborted) {
                state.unknown.addAll(roots.subList(index, roots.size()));
                break;
            }
        }
        return state.result();
    }

    private static boolean isMetadata(Path path) {
        Path name = path.getFileName();
        return name != null && METADATA.contains(name.toString());
    }

    private static boolean isBuildOutputDirectory(Path directory, List<Path> roots, Set<Path> excluded) {
        if (excluded.contains(directory)) return true;
        Path name = directory.getFileName();
        return name != null && BUILD_OUTPUT.contains(name.toString()) && roots.contains(directory.getParent());
    }

    private static boolean isBuildOutput(Path path, List<Path> roots, Set<Path> excluded) {
        for (Path ancestor = path.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
            if (roots.contains(ancestor)) return false;
            if (isBuildOutputDirectory(ancestor, roots, excluded)) return true;
        }
        return false;
    }

    private static boolean insideCapturedRoots(Path path, List<Path> roots) {
        if (isCaptureStorage(path)) return false;
        for (Path root : roots) {
            if (!path.startsWith(root) || isMetadata(root)) continue;
            boolean metadata = false;
            for (Path component : root.relativize(path)) {
                if (isMetadata(component)) { metadata = true; break; }
            }
            if (!metadata) return true;
        }
        return false;
    }

    private static boolean isCaptureStorage(Path path) {
        return ACTIVE_STORAGE.stream().anyMatch(path::startsWith);
    }

    private static Entry readEntry(Path path, BasicFileAttributes attributes, ScanState state) {
        String type = attributes.isSymbolicLink() ? "link" : attributes.isRegularFile() ? "file" : "special";
        if ("link".equals(type)) {
            // Its target/subtree is deliberately uninspected. If an earlier
            // real directory is replaced by this link, absent children must
            // not be reported as deleted just because traversal stops here.
            state.unknown.add(path);
            try {
                // Record the link itself. Never open or hash the target,
                // including links to files outside the selected projects.
                byte[] target = Files.readSymbolicLink(path).toString().getBytes(StandardCharsets.UTF_8);
                if (target.length > state.limits.maxHashBytes() - state.hashedBytes) {
                    return unhashed(path, type, attributes.size(), state, "The byte-hashing limit was reached.");
                }
                state.hashedBytes += target.length;
                return new Entry(type, target.length, sha256().digest(target), null,
                        "Symbolic-link changes cannot be displayed as a text-file comparison.");
            } catch (IOException | RuntimeException failure) {
                return unhashed(path, type, attributes.size(), state, "The symbolic link could not be read.");
            }
        }
        if (!"file".equals(type)) {
            return new Entry(type, attributes.size(), null, null,
                    "This filesystem entry is not a regular text file.");
        }
        if (attributes.size() > state.limits.maxHashBytes() - state.hashedBytes) {
            return unhashed(path, type, attributes.size(), state, "The byte-hashing limit was reached.");
        }
        BlobStore store = state.bytes;
        long checkpoint = store == null ? 0 : store.size;
        String extension = extensionOf(path);
        boolean textFile = state.limits.textExtensions().contains(extension);
        boolean knownBinary = !textFile && KNOWN_BINARY_EXTENSIONS.contains(extension);
        boolean retain = !knownBinary && attributes.size() <= state.limits.maxFileTextBytes()
                && attributes.size() <= Integer.MAX_VALUE && store != null
                && store.canAppend(attributes.size(), textFile);
        String unavailable = attributes.size() > state.limits.maxFileTextBytes()
                || attributes.size() > Integer.MAX_VALUE
                ? "The file exceeds the per-file text comparison limit."
                : knownBinary ? BINARY_NOTE
                : store == null || !store.writable
                        ? "Temporary snapshot storage is unavailable."
                        : byteLimitNote(store);
        MessageDigest digest = sha256();
        long readBytes = 0;
        boolean committed = false;
        try {
            // walkFileTree does not follow links. Recheck the containing path
            // before opening to reject an ancestor replaced by an outside link.
            Path realParent = path.getParent().toRealPath();
            if (!realParent.equals(path.getParent()) || state.roots.stream().noneMatch(realParent::startsWith)) {
                return unhashed(path, type, attributes.size(), state, "The path left the selected project roots.");
            }
            try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[32 * 1024];
                while (true) {
                    if (state.expired()) return unhashed(path, type, attributes.size(), state, "File capture was interrupted or timed out.");
                    long remainingHash = state.limits.maxHashBytes() - state.hashedBytes;
                    if (remainingHash == 0) {
                        if (readBytes == attributes.size()) break;
                        return unhashed(path, type, attributes.size(), state, "The byte-hashing limit was reached.");
                    }
                    int count = input.read(buffer, 0, (int) Math.min(buffer.length, remainingHash));
                    if (count < 0) break;
                    digest.update(buffer, 0, count);
                    state.hashedBytes += count;
                    readBytes += count;
                    if (retain && !textFile && containsNul(buffer, count)) {
                        // Only non-source files are sniffed; source text is always kept.
                        retain = false;
                        unavailable = BINARY_NOTE;
                        store.rollback(checkpoint);
                    } else if (retain) {
                        if (readBytes > state.limits.maxFileTextBytes() || readBytes > Integer.MAX_VALUE) {
                            retain = false;
                            unavailable = "The file exceeds the per-file text comparison limit.";
                            store.rollback(checkpoint);
                        } else if (!store.canAppend(count, textFile)) {
                            retain = false;
                            unavailable = byteLimitNote(store);
                            store.rollback(checkpoint);
                        } else {
                            try { store.append(buffer, count); }
                            catch (IOException failure) {
                                retain = false;
                                unavailable = "The file contents could not be saved to temporary snapshot storage.";
                                store.rollback(checkpoint);
                            }
                        }
                    }
                }
            }
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!after.isRegularFile() || readBytes != attributes.size() || attributes.size() != after.size()
                    || !attributes.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(attributes.fileKey(), after.fileKey())) {
                return unhashed(path, type, after.size(), state, "The file changed while it was being captured.");
            }
            byte[] hash = digest.digest();
            Entry original = state.baseline == null ? null : state.baseline.entries().get(path);
            boolean same = original != null && "file".equals(original.type())
                    && original.digest() != null && Arrays.equals(hash, original.digest());
            // Final bytes identical to the baseline already have an immutable
            // representation. Do not keep a second copy for unchanged files.
            if (same && original.bytes() != null) {
                return new Entry(type, readBytes, hash, original.bytes(), null);
            }
            if (!retain) return new Entry(type, readBytes, hash, null, unavailable);
            Charset charset;
            try {
                charset = state.charsetResolver.apply(path);
                if (charset == null) charset = StandardCharsets.UTF_8;
            } catch (RuntimeException failure) {
                return new Entry(type, readBytes, hash, null, "The file's character encoding could not be resolved.");
            }
            StoredBytes saved = new StoredBytes(store, checkpoint, (int) readBytes, charset);
            committed = true;
            return new Entry(type, readBytes, hash, saved, null);
        } catch (IOException | RuntimeException failure) {
            return unhashed(path, type, attributes.size(), state, "The file could not be read completely.");
        } finally {
            if (!committed && store != null) store.rollback(checkpoint);
        }
    }

    private static String byteLimitNote(BlobStore store) {
        return "The temporary snapshot byte limit (" + store.limit / MIB + " MiB) was reached. "
                + "Raise the snapshot storage limit in the Codex preferences.";
    }

    private static boolean containsNul(byte[] buffer, int count) {
        for (int index = 0; index < count; index++) if (buffer[index] == 0) return true;
        return false;
    }

    private static Entry unhashed(Path path, String type, long size, ScanState state, String reason) {
        state.problem(reason + " " + path);
        return new Entry(type, size, null, null, reason);
    }

    private static Entry directoryEntry() {
        return new Entry("directory", -1, null, null,
                "A directory replaced or was replaced by this filesystem entry.");
    }

    private record Text(String value, boolean available, String note) { }

    private static Text decode(Entry entry) {
        if (entry == null) return new Text("", true, null);
        StoredBytes saved = entry.bytes();
        if (saved == null) return new Text("", false, entry.note());
        byte[] bytes;
        try { bytes = saved.store().read(saved.offset(), saved.length()); }
        catch (IOException | RuntimeException failure) {
            return new Text("", false, "The saved request contents could not be read from temporary snapshot storage.");
        }
        if (!Arrays.equals(entry.digest(), sha256().digest(bytes))) {
            return new Text("", false, "The saved request contents failed their integrity check.");
        }
        // Decode with the Eclipse-resolved charset (file, folder, project or workspace setting).
        // Bytes that do not match it are shown as U+FFFD instead of hiding the whole diff, so a
        // wrong encoding setting is visible in the comparison itself.
        String text = new String(bytes, saved.charset());
        if (text.indexOf('\0') >= 0) return new Text("", false, "Binary contents cannot be compared as text.");
        return new Text(text, true, null);
    }

    private static Change change(Path path, String kind, Entry before, Entry after) {
        Text first = decode(before), last = decode(after);
        boolean available = first.available() && last.available();
        return new Change(path, kind, first.value(), last.value(), available,
                available ? "Saved filesystem contents from request start and completion."
                        : joinNotes(first.note(), last.note()));
    }

    private static String joinNotes(String first, String second) {
        if (first == null || first.isBlank()) return second;
        if (second == null || second.isBlank() || first.equals(second)) return first;
        return first + " " + second;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 is unavailable", impossible); }
    }
}
