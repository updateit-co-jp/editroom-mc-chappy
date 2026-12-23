package jp.updateit.editroom.mcchappy.ui;

import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/** Reproduces v0.15.5's 512 MiB SHA-256 quota hiding a later Java source edit. */
public final class WorkspaceChangeCaptureHashBudgetTestMain {
    private WorkspaceChangeCaptureHashBudgetTestMain() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codex-hash-budget-").toRealPath();
        try {
            Path output = root.resolve("large-binary.dat");
            try (RandomAccessFile file = new RandomAccessFile(output.toFile(), "rw")) {
                // Sparse file: little actual disk usage; still exercises real
                // streamed hashing of more than the old aggregate quota.
                file.setLength(512L * 1024 * 1024 + 1024);
            }
            Path changed = root.resolve("src/main/java/jp/updateit/hive/controller/"
                    + "api/post/sharepublic/RegisterpasswordController.java");
            Files.createDirectories(changed.getParent());
            Files.writeString(changed, "class RegisterpasswordController { int value = 1; }\n",
                    StandardCharsets.UTF_8);
            try (WorkspaceChangeCapture.Snapshot snapshot =
                    WorkspaceChangeCapture.capture(List.of(root), ignored -> StandardCharsets.UTF_8)) {
                Files.writeString(changed, "class RegisterpasswordController { int value = 2; }\n",
                        StandardCharsets.UTF_8);
                WorkspaceChangeCapture.Result result = snapshot.finish();
                if (!result.complete()) throw new AssertionError("Scan incomplete: " + result.diagnostic());
                if (result.changes().size() != 1 || !changed.equals(result.changes().getFirst().path())) {
                    throw new AssertionError("Java edit disappeared after large unmodified binary: " + result.changes());
                }
                WorkspaceChangeCapture.Change edit = result.changes().getFirst();
                if (!edit.available() || !edit.before().contains("value = 1")
                        || !edit.after().contains("value = 2")) {
                    throw new AssertionError("Missing original/updated text: " + edit.note());
                }
                System.out.println("PASS: >512 MiB unchanged asset followed by an exact Java-source comparison");
            }
        } finally {
            try (var walk = Files.walk(root)) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
