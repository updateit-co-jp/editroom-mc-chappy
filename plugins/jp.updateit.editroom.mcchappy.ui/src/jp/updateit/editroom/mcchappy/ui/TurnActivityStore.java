package jp.updateit.editroom.mcchappy.ui;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.Archive;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.SectionSummary;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.Snapshot;

/**
 * Workspace-private supplement, not an independent history. A normal tool
 * costs only an opaque ID: its text comes from the current full CLI turn.
 * The only extra text is the bounded display data the CLI could not supply.
 * All filesystem operations run outside the UI thread.
 */
final class TurnActivityStore {
    private static final int VERSION = 1;
    private static final int MAX_TURNS = 2_000;
    private static final long MAX_BYTES = 32L << 20;
    private static final int RECORD_LIMIT = 1 << 20;
    private static final String SUFFIX = ".activity";
    private final Path directory;

    TurnActivityStore(Path directory) {
        this.directory = directory;
    }

    static String digest(String value) {
        return HexFormat.of().formatHex(hash(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] hash(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Path file(String key) {
        return directory.resolve(digest(key) + SUFFIX);
    }

    synchronized void write(String key, String identity, Archive observed, Archive cli) throws IOException {
        if (observed.snapshot().sections().isEmpty()) return;
        byte[] bytes = encode(key, identity, observed, cli);
        if (bytes.length + 32 > RECORD_LIMIT) return;
        boolean posix = directory.getFileSystem().supportedFileAttributeViews().contains("posix");
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (posix) Files.createDirectory(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            else Files.createDirectory(directory);
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        Path temporary = posix ? Files.createTempFile(directory, ".saving-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                : Files.createTempFile(directory, ".saving-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary, LinkOption.NOFOLLOW_LINKS)) {
                output.write(hash(bytes));
                output.write(bytes);
            }
            Files.move(temporary, file(key), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        prune(false);
    }

    private static byte[] encode(String key, String identity, Archive observed, Archive cli) throws IOException {
        Map<String, SectionSummary> available = new HashMap<>();
        if (cli != null) cli.snapshot().sections().forEach(row -> available.put(row.id(), row));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(VERSION);
            out.writeUTF(digest(key));
            out.writeUTF(identity);
            out.writeInt(observed.snapshot().sections().size());
            for (SectionSummary row : observed.snapshot().sections()) {
                out.writeUTF(digest(row.id()));
                SectionSummary original = available.get(row.id());
                String detail = observed.details().getOrDefault(row.id(), "");
                // Without a current, verifiable turn keep only the ordering.
                // A partial status must not supersede a final CLI result.
                boolean extra = cli != null && (row.completed() || original == null)
                        && (original == null || !row.summary().equals(original.summary())
                            || !detail.equals(cli.details().getOrDefault(row.id(), "")));
                out.writeBoolean(extra);
                if (extra) {
                    out.writeUTF(row.label());
                    out.writeUTF(row.summary());
                    out.writeUTF(detail);
                    out.writeBoolean(row.event());
                }
                if (bytes.size() > RECORD_LIMIT) throw new IOException("Activity record limit");
            }
        }
        return bytes.toByteArray();
    }

    synchronized Archive read(String key, String identity, Archive cli) {
        Path path = file(key);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return cli;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(RECORD_LIMIT + 1);
            if (data.length <= 32 || data.length > RECORD_LIMIT) return cli;
            byte[] bytes = Arrays.copyOfRange(data, 32, data.length);
            if (!MessageDigest.isEqual(Arrays.copyOf(data, 32), hash(bytes))) return cli;
            return decode(key, identity, bytes, cli);
        } catch (IOException | RuntimeException error) {
            return cli;
        }
    }

    private static Archive decode(String key, String identity, byte[] bytes, Archive cli) throws IOException {
        Map<String, SectionSummary> remaining = new LinkedHashMap<>();
        cli.snapshot().sections().forEach(row -> remaining.put(digest(row.id()), row));
        Map<String, String> details = new HashMap<>(cli.details());
        List<SectionSummary> rows = new ArrayList<>();
        var seen = new HashSet<String>();
        try (var input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readInt() != VERSION || !input.readUTF().equals(digest(key))) return cli;
            String savedIdentity = input.readUTF();
            if (!savedIdentity.isEmpty() && !savedIdentity.equals(identity)) return cli;
            int count = input.readInt();
            if (count < 1 || count > TurnActivityTracker.MAX_SUMMARY_SECTIONS) return cli;
            for (int i = 0; i < count; i++) {
                String token = input.readUTF();
                if (!seen.add(token)) return cli;
                SectionSummary row = remaining.remove(token);
                if (input.readBoolean()) {
                    String label = input.readUTF();
                    String summary = input.readUTF();
                    String body = input.readUTF();
                    boolean event = input.readBoolean();
                    if (label.isBlank() || summary.isBlank() || summary.length() > 180
                            || body.length() > 4_500) return cli;
                    String id = row == null ? "local:" + token : row.id();
                    row = new SectionSummary(id, label, summary, true, event, !body.isBlank());
                    if (!body.isBlank()) details.put(id, body);
                    else details.remove(id);
                }
                if (row != null) rows.add(row);
            }
            if (input.available() != 0) return cli;
        }
        // Do not discard CLI-only items when capture was partial or interrupted.
        rows.addAll(remaining.values());
        if (rows.size() > TurnActivityTracker.MAX_SUMMARY_SECTIONS) return cli;
        return new Archive(new Snapshot(1L, rows), details);
    }

    synchronized void clear() throws IOException {
        if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            prune(true);
            try (var files = Files.newDirectoryStream(directory, ".saving-*.tmp")) {
                for (Path path : files) Files.deleteIfExists(path);
            }
        }
    }

    private void prune(boolean all) throws IOException {
        record Entry(Path path, long modified, long size) { }
        ArrayList<Entry> entries = new ArrayList<>();
        long bytes = 0;
        try (var files = Files.newDirectoryStream(directory, "*" + SUFFIX)) {
            for (Path path : files) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                long size = Files.size(path);
                bytes += size;
                entries.add(new Entry(path, Files.getLastModifiedTime(path).toMillis(), size));
            }
        }
        entries.sort(Comparator.comparingLong(Entry::modified));
        int count = entries.size();
        for (Entry entry : entries) {
            if (!all && count <= MAX_TURNS && bytes <= MAX_BYTES) break;
            Files.deleteIfExists(entry.path());
            bytes -= entry.size();
            count--;
        }
    }
}
