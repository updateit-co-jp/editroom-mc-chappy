package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** The CLI is authoritative for ordinary rows; the supplement carries only differences. */
public final class TurnActivityStoreTestMain {
    private TurnActivityStoreTestMain() { }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("activity-test-");
        try {
            Path records = dir.resolve("v1");
            var store = new TurnActivityStore(records);
            var live = new TurnActivityTracker();
            live.ensureWorkingPlaceholder("Thinking", "working");
            check(live.archive().snapshot().sections().isEmpty(), "no persistent placeholder");
            live.replace("transport:status", "Tools", "Codex is working");
            live.begin("call-A", "Command", "$ same");
            live.begin("call-B", "Command", "$ same");
            live.complete("call-B", "Command", "$ same\nCLI_ONLY");
            live.complete("call-A", "Command", "$ same\nfirst");
            live.complete("call-A", "Command", "$ same\nfirst");
            live.event("Session", "Timing");
            live.complete("absent", "Tool", "Tool/do\n不足分");
            live.complete("truncated", "Tool", "MCP/show\nvisible tail");
            var cli = new TurnActivityTracker();
            cli.complete("call-B", "Command", "$ same\nCLI_ONLY");
            cli.complete("call-A", "Command", "$ same\nfirst");
            cli.complete("truncated", "Tool", "MCP/show\npartial");
            live.settle();
            var expected = live.archive();
            check(expected.snapshot().sections().size() == 5, "temporary working status is not an operation");
            var reference = cli.archive();
            store.write("workspace/thread/turn", "same", expected, reference);
            var cold = new TurnActivityStore(records);
            var restored = cold.read("workspace/thread/turn", "same", reference);
            check(restored.snapshot().sections().size() == 5 && restored.snapshot().operationCount() == 4,
                    "timing is retained but excluded from the operation count");
            check(signature(restored).equals(signature(expected)), "ordered summaries and visible details");
            check(cold.read("workspace/fork/turn", "same", reference) == reference, "fork");
            check(cold.read("workspace/thread/other", "same", reference) == reference, "different turn");
            check(cold.read("workspace/thread/turn", "rollback", reference) == reference, "changed item set");
            check(new TurnActivityStore(dir.resolve("other")).read("workspace/thread/turn", "same", reference)
                    == reference, "workspace");
            Path file;
            try (var files = Files.list(records)) { file = files.findFirst().orElseThrow(); }
            check(!file.getFileName().toString().contains("thread"), "opaque filename");
            String raw = Files.readString(file, java.nio.charset.StandardCharsets.ISO_8859_1);
            check(!raw.contains("CLI_ONLY") && !raw.contains("call-B") && !raw.contains("$ same"),
                    "ordinary CLI items must not be duplicated locally");
            if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                check(Files.getPosixFilePermissions(file).equals(PosixFilePermissions.fromString("rw-------")),
                        "private record permissions");
                check(Files.getPosixFilePermissions(records).equals(PosixFilePermissions.fromString("rwx------")),
                        "private directory permissions");
            }
            byte[] old = Files.readAllBytes(file);
            old[old.length - 1] ^= 1;
            Files.write(file, old);
            check(cold.read("workspace/thread/turn", "same", reference) == reference, "damaged record");
            Files.write(file, new byte[] { 1, 2 });
            check(cold.read("workspace/thread/turn", "same", reference) == reference, "partial record");
            cold.write("workspace/thread/turn", "same", expected, reference);
            check(signature(cold.read("workspace/thread/turn", "same", reference)).equals(signature(expected)),
                    "retry replaces damaged record");
            var one = new TurnActivityTracker();
            one.begin("call-A", "Command", "$ same");
            var partial = one.archive(false);
            cold.write("partial", "", partial, null);
            var interrupted = cold.read("partial", "fresh", reference);
            check(interrupted.snapshot().sections().getFirst().id().equals("call-A")
                    && interrupted.snapshot().sections().size() == 3
                    && interrupted.details().get("call-A").endsWith("first"),
                    "interrupted capture must not discard CLI-only items or overwrite final details");
            cold.write("interrupted", "same", partial, reference);
            check(cold.read("interrupted", "same", reference).details().get("call-A").endsWith("first"),
                    "incomplete live item cannot override CLI completion");
            var abandoned = Files.writeString(records.resolve(".saving-abandoned.tmp"), "interrupted write");
            cold.clear();
            check(!Files.exists(abandoned), "no interrupted write after opt-out");
            check(cold.read("workspace/thread/turn", "same", reference) == reference, "disabled and cleared");
            check(cold.read("partial", "fresh", reference) == reference, "all saved turns cleared");
            System.out.println("ACTIVITY HISTORY ORDER / REDACTION / COLD READ / PARTIAL / CORRUPTION PASSED");
        } finally {
            try (var files = Files.walk(dir)) {
                for (Path part : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(part);
            }
        }
    }

    private static List<String> signature(TurnActivityTracker.Archive value) {
        return value.snapshot().sections().stream().map(row -> row.label() + ":" + row.summary()
                + ":" + row.hasDetails() + ":" + value.details().getOrDefault(row.id(), "")).toList();
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
