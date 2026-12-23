package jp.updateit.editroom.mcchappy.ui;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;

/** Bounded local snapshot cache. Missing captures never fall back to current files. */
final class HistoricalReviewStore {
    private static final long MAX_MEMORY_CHARS = 4L * 1024 * 1024;
    private static final long MAX_PENDING_CHARS = 8L * 1024 * 1024;
    private static final int MAX_PENDING_WRITES = 128;
    private static final long MAX_DISK_BYTES = 256L * 1024 * 1024;
    private static final int MAX_STRING_BYTES = 8 * 1024 * 1024;
    private static final int MAGIC = 0x43465831;
    private final LinkedHashMap<String, HistoricalFileReview> memory = new LinkedHashMap<>(16, .75f, true);
    private final java.util.Set<String> unverified = new java.util.HashSet<>();
    private final java.util.Set<String> pending = new java.util.HashSet<>();
    private Path directory;
    private long memoryChars;
    private long pendingChars;
    private int writeCount;
    private int pendingCount;
    private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);

    private record WriteResult(HistoricalFileReview review, boolean saved) { }

    synchronized void setDirectory(Path directory) {
        this.directory = directory == null ? null : directory.toAbsolutePath().normalize();
    }

    static String key(String thread, String turn, String item, String path) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : new String[] { thread, turn, item, path }) {
                byte[] bytes = String.valueOf(field).getBytes(StandardCharsets.UTF_8);
                digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
                digest.update((byte) ':');
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Fast path on the notification thread; disk writes are serialized on a worker. */
    synchronized void put(String key, HistoricalFileReview review) {
        if (review == null || !review.available()) return;
        if (memory.containsKey(key) || pending.contains(key)) return;
        remember(key, review);
        Path base = directory;
        // A replayed operation may have fallen out of memory while its original
        // snapshot is still on disk. Validate that identity on the worker/get path.
        if (base != null) unverified.add(key);
        long weight = size(review);
        if (base != null && pendingCount < MAX_PENDING_WRITES && pendingChars + weight <= MAX_PENDING_CHARS) {
            enqueue(base, key, review);
        }
    }

    /**
     * Worker-only path for a completed filesystem capture. Wait outside the
     * monitor when the writer is full, and finish saving each review before its
     * caller publishes the capture index. Unlike notification patches, captured
     * bytes and unavailable reasons have no server history fallback.
     */
    boolean putCaptured(String key, HistoricalFileReview review) {
        if (review == null) return false;
        for (;;) {
            CompletableFuture<?> waitFor;
            CompletableFuture<WriteResult> admitted = null;
            synchronized (this) {
                HistoricalFileReview existing = memory.get(key);
                HistoricalFileReview candidate = existing == null ? review : existing;
                Path base = directory;
                if (base == null) {
                    remember(key, candidate);
                    return false;
                }
                long weight = size(candidate);
                if (weight > MAX_PENDING_CHARS) return false;
                if (!pending.contains(key) && pendingCount < MAX_PENDING_WRITES
                        && pendingChars + weight <= MAX_PENDING_CHARS) {
                    remember(key, candidate);
                    unverified.add(key);
                    admitted = enqueue(base, key, candidate);
                }
                waitFor = admitted == null ? writes : admitted;
            }
            if (admitted != null) return admitted.join().saved();
            // A failed older notification must not prevent this capture from
            // retrying its own bounded admission after that queue has drained.
            waitFor.handle((value, error) -> null).join();
        }
    }

    /** The caller holds this store's monitor; all disk writes share this chain. */
    private CompletableFuture<WriteResult> enqueue(Path base, String key, HistoricalFileReview review) {
        long weight = size(review);
        pending.add(key);
        pendingChars += weight;
        pendingCount++;
        boolean prune = ++writeCount % 32 == 1;
        CompletableFuture<WriteResult> result = writes.handle((value, error) -> null).thenApplyAsync(ignored -> {
            try {
                WriteResult written = write(base, key, review, prune);
                synchronized (this) {
                    if (base.equals(directory)) {
                        remember(key, written.review());
                        if (written.saved()) unverified.remove(key);
                    }
                }
                return written;
            } finally {
                synchronized (this) { pending.remove(key); pendingChars -= weight; pendingCount--; }
            }
        });
        writes = result.thenApply(ignored -> null);
        return result;
    }

    /** Called from a worker; snapshot I/O must not block SWT. */
    HistoricalFileReview get(String key) {
        Path base;
        HistoricalFileReview candidate;
        synchronized (this) {
            candidate = memory.get(key);
            if (candidate != null && !unverified.contains(key)) return candidate;
            base = directory;
        }
        if (base == null) return candidate;
        HistoricalFileReview saved = read(base.resolve(key + ".snapshot"));
        if (saved == null) return candidate;
        synchronized (this) {
            if (base.equals(directory)) {
                remember(key, saved);
                unverified.remove(key);
            }
        }
        return saved;
    }

    private static HistoricalFileReview read(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > 3L * MAX_STRING_BYTES) return null;
            try (DataInputStream in = new DataInputStream(Files.newInputStream(file))) {
                if (in.readInt() != MAGIC) return null;
                boolean full = in.readBoolean(), available = in.readBoolean();
                HistoricalFileReview review = new HistoricalFileReview(readString(in), readString(in),
                        full, available, readString(in));
                if (in.read() != -1) return null;
                return review;
            }
        } catch (IOException | RuntimeException error) { return null; } // a corrupt cache is not authoritative
    }

    private synchronized void remember(String key, HistoricalFileReview review) {
        HistoricalFileReview old = memory.put(key, review);
        if (old != null) memoryChars -= size(old);
        memoryChars += size(review);
        while (memory.size() > 128 || (memory.size() > 1 && memoryChars > MAX_MEMORY_CHARS)) {
            String first = memory.keySet().iterator().next();
            memoryChars -= size(memory.remove(first));
            unverified.remove(first);
        }
    }

    private static long size(HistoricalFileReview review) {
        return (long) review.before().length() + review.after().length()
                + (review.note() == null ? 0 : review.note().length());
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_STRING_BYTES) throw new IOException("Invalid snapshot string length");
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) throw new IOException("Truncated snapshot");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeString(DataOutputStream out, String text) throws IOException {
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) throw new IOException("Snapshot too large");
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static WriteResult write(Path base, String key, HistoricalFileReview review, boolean prune) {
        Path temporary = null;
        boolean saved = false;
        try {
            Path file = base.resolve(key + ".snapshot");
            HistoricalFileReview original = read(file);
            if (original != null) return new WriteResult(original, true);
            Files.createDirectories(base);
            temporary = Files.createTempFile(base, ".snapshot-", ".tmp");
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(temporary))) {
                out.writeInt(MAGIC);
                out.writeBoolean(review.fullContent());
                out.writeBoolean(review.available());
                writeString(out, review.before());
                writeString(out, review.after());
                writeString(out, review.note());
            }
            // Only a missing or corrupt entry reaches this point. A valid
            // recorded operation remains immutable, including after eviction.
            try { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException error) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            saved = true;
            // Bound the cache on disk. An evicted capture is explicitly unavailable.
            if (prune) try (var paths = Files.list(base)) {
                var snapshots = paths.filter(p -> p.getFileName().toString().endsWith(".snapshot"))
                        .sorted(Comparator.comparingLong(HistoricalReviewStore::modified)).toList();
                long total = 0;
                for (Path path : snapshots) total += Files.size(path);
                int count = snapshots.size();
                for (Path path : snapshots) {
                    if (total <= MAX_DISK_BYTES && count <= 4096) break;
                    count--;
                    total -= Files.size(path);
                    Files.deleteIfExists(path);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Notification caching remains best effort. Captured reviews report
            // this failure so their file index cannot silently claim durability.
        } finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
        return new WriteResult(review, saved);
    }

    private static long modified(Path path) {
        try { return Files.getLastModifiedTime(path).toMillis(); }
        catch (IOException ignored) { return 0L; }
    }

    synchronized CompletableFuture<Void> pendingWrites() { return writes; }
}
