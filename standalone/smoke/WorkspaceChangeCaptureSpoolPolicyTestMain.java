package jp.updateit.editroom.mcchappy.ui;

import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Reproduces "The temporary snapshot byte limit was reached." for a small
 * source edit. Unrelated binary or bulk files must not consume the spool that
 * a later source comparison needs, in either storage mode.
 */
public final class WorkspaceChangeCaptureSpoolPolicyTestMain {
    private static final long MIB = 1024L * 1024;
    private static final String DEFAULT_TEXT = WorkspaceChangeCapture.DEFAULT_TEXT_EXTENSIONS;

    private WorkspaceChangeCaptureSpoolPolicyTestMain() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codex-spool-policy-").toRealPath();
        try {
            preferenceParsing();
            for (WorkspaceChangeCapture.StorageMode mode : WorkspaceChangeCapture.StorageMode.values()) {
                binaryNoiseDoesNotStarveSource(root.resolve("noise-" + mode), mode);
                bulkTextLeavesReserveForSource(root.resolve("bulk-" + mode), mode);
                multiChunkSourceRoundTrips(root.resolve("chunk-" + mode), mode);
            }
            knownBinaryIsNeverSpooled(root.resolve("known"));
            System.out.println("PASS: spool policy: binary noise, 75% reserve, multi-chunk memory/disk, preferences");
        } finally {
            try (var walk = Files.walk(root)) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    /** 40 MiB of NUL-filled files with an unlisted extension, against a 16 MiB spool. */
    private static void binaryNoiseDoesNotStarveSource(Path dir, WorkspaceChangeCapture.StorageMode mode) throws Exception {
        Path source = write(dir.resolve("src/jp/updateit/ProfileManager.java"), "class ProfileManager { int v = 1; }\n");
        for (int index = 0; index < 40; index++) {
            sparse(dir.resolve("assets/asset-" + index + ".assetdat"), MIB);
        }
        try (WorkspaceChangeCapture.Snapshot snapshot = capture(dir, 16 * MIB, mode)) {
            write(source, "class ProfileManager { int v = 2; }\n");
            WorkspaceChangeCapture.Result result = snapshot.finish();
            requireComplete(result);
            equal(1, result.changes().size(), mode + ": only the source edit is reported");
            WorkspaceChangeCapture.Change change = result.changes().getFirst();
            require(change.available(), mode + ": source edit must not hit the byte limit: " + change.note());
            equal("class ProfileManager { int v = 1; }\n", change.before(), mode + ": original source text");
            equal("class ProfileManager { int v = 2; }\n", change.after(), mode + ": final source text");
        }
    }

    /** Bulk text of an unlisted extension may fill only 75%; source keeps the rest. */
    private static void bulkTextLeavesReserveForSource(Path dir, WorkspaceChangeCapture.StorageMode mode) throws Exception {
        Path source = write(dir.resolve("src/Thing.java"), "class Thing { int v = 1; }\n");
        List<Path> bulk = new java.util.ArrayList<>();
        for (int index = 0; index < 40; index++) {
            bulk.add(write(dir.resolve("notes/bulk-" + index + ".unlisted"), "x".repeat((int) MIB)));
        }
        try (WorkspaceChangeCapture.Snapshot snapshot = capture(dir, 16 * MIB, mode)) {
            write(source, "class Thing { int v = 2; }\n");
            for (Path file : bulk) write(file, "y".repeat((int) MIB));
            // Stream like production does: 40 decoded MiB at once would only test the heap.
            WorkspaceChangeCapture.Change[] edit = {null};
            int[] limited = {0};
            WorkspaceChangeCapture.Completion completion = snapshot.finish(Set.of(), change -> {
                if (change.path().equals(source)) edit[0] = change;
                else if (!change.available() && change.note().contains("16 MiB")) limited[0]++;
            });
            require(completion.complete(), "capture must be complete: " + completion.diagnostic());
            require(edit[0] != null, mode + ": source edit must be reported");
            require(edit[0].available(), mode + ": source edit keeps its reserved room: " + edit[0].note());
            equal("class Thing { int v = 1; }\n", edit[0].before(), mode + ": reserved original source text");
            equal("class Thing { int v = 2; }\n", edit[0].after(), mode + ": reserved final source text");
            require(limited[0] > 0, mode + ": bulk text beyond 75% must report the spool limit explicitly");
        }
    }

    /** A 1.5 MiB source crosses the 1 MiB memory chunk boundary; every byte must survive. */
    private static void multiChunkSourceRoundTrips(Path dir, WorkspaceChangeCapture.StorageMode mode) throws Exception {
        StringBuilder before = new StringBuilder();
        while (before.length() < 3 * MIB / 2) before.append("line ").append(before.length()).append('\n');
        String original = before.toString();
        String edited = original.substring(0, original.length() - 4) + "EDIT\n";
        Path source = write(dir.resolve("src/Big.java"), original);
        try (WorkspaceChangeCapture.Snapshot snapshot = capture(dir, 16 * MIB, mode)) {
            write(source, edited);
            WorkspaceChangeCapture.Change edit = change(snapshot.finish(), source);
            require(edit.available(), mode + ": multi-chunk source must be available: " + edit.note());
            require(original.equals(edit.before()), mode + ": original bytes intact across chunks");
            require(edited.equals(edit.after()), mode + ": final bytes intact across chunks");
        }
    }

    /** Listed known-binary extensions are never copied, so changing them cannot consume the spool. */
    private static void knownBinaryIsNeverSpooled(Path dir) throws Exception {
        Path image = write(dir.resolve("icons/logo.png"), "before-bytes");
        try (WorkspaceChangeCapture.Snapshot snapshot = capture(dir, 16 * MIB, WorkspaceChangeCapture.StorageMode.MEMORY)) {
            write(image, "after-bytes");
            WorkspaceChangeCapture.Change edit = change(snapshot.finish(), image);
            require(!edit.available(), "known binary edit must not show text");
            equal(WorkspaceChangeCapture.BINARY_NOTE, edit.note(), "known binary note");
        }
    }

    private static void preferenceParsing() {
        equal(Set.of("java", "kt", "py"), WorkspaceChangeCapture.parseTextExtensions(" *.Java, .kt\npy;;  "),
                "extensions ignore case, wildcard, dot and mixed separators");
        equal(Set.of(), WorkspaceChangeCapture.parseTextExtensions("  "), "blank list keeps no extra text types");
        equal(Set.of("c"), WorkspaceChangeCapture.parseTextExtensions("c a/b ../x"), "invalid tokens are dropped");
        equal(Set.of(), WorkspaceChangeCapture.parseTextExtensions(null), "null list parses as empty");
        equal(WorkspaceChangeCapture.StorageMode.DISK, WorkspaceChangeCapture.StorageMode.parse(" DISK "), "disk mode");
        equal(WorkspaceChangeCapture.StorageMode.MEMORY, WorkspaceChangeCapture.StorageMode.parse("memory"), "memory mode");
        equal(WorkspaceChangeCapture.StorageMode.MEMORY, WorkspaceChangeCapture.StorageMode.parse(null), "default is memory");
        equal(512 * MIB, WorkspaceChangeCapture.limits(0, WorkspaceChangeCapture.StorageMode.MEMORY, DEFAULT_TEXT)
                .maxSpoolBytes(), "non-positive size falls back to 512 MiB");
        equal(16 * MIB, WorkspaceChangeCapture.limits(1, WorkspaceChangeCapture.StorageMode.MEMORY, DEFAULT_TEXT)
                .maxSpoolBytes(), "small sizes clamp to 16 MiB");
        equal(4096 * MIB, WorkspaceChangeCapture.limits(999_999, WorkspaceChangeCapture.StorageMode.DISK, DEFAULT_TEXT)
                .maxSpoolBytes(), "large sizes clamp to 4 GiB");
        equal(1024 * MIB, WorkspaceChangeCapture.limits(1024, WorkspaceChangeCapture.StorageMode.DISK, DEFAULT_TEXT)
                .maxSpoolBytes(), "1 GiB can be selected");
    }

    private static WorkspaceChangeCapture.Snapshot capture(Path root, long spoolBytes,
            WorkspaceChangeCapture.StorageMode mode) {
        return WorkspaceChangeCapture.capture(List.of(root), ignored -> StandardCharsets.UTF_8,
                new WorkspaceChangeCapture.Limits(200_000, Long.MAX_VALUE, 30_000, spoolBytes, 2 * MIB,
                        mode, WorkspaceChangeCapture.parseTextExtensions(DEFAULT_TEXT)));
    }

    private static WorkspaceChangeCapture.Change change(WorkspaceChangeCapture.Result result, Path path) {
        requireComplete(result);
        return result.changes().stream().filter(change -> change.path().equals(path)).findFirst()
                .orElseThrow(() -> new AssertionError("missing change for " + path + ": " + result.changes()));
    }

    private static void requireComplete(WorkspaceChangeCapture.Result result) {
        require(result.complete(), "capture must be complete: " + result.diagnostic());
    }

    private static Path write(Path file, String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private static void sparse(Path file, long length) throws Exception {
        Files.createDirectories(file.getParent());
        try (RandomAccessFile output = new RandomAccessFile(file.toFile(), "rw")) {
            output.setLength(length);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void equal(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
