package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;

/** Tests actual snapshot/patch code; the Eclipse API is stubbed by verify-file-review.sh. */
public final class FileChangeHistoryTestMain {
    private FileChangeHistoryTestMain() { }
    public static void main(String[] args) throws Exception {
        patchValidation();
        immutableOperationsAndRestart();
        concurrentOwners();
        onePassRecordedOperation();
        storedContent();
        corruptCache();
        System.out.println("OPERATION HISTORY: PATCH VALIDATION, IMMUTABILITY, RESTART AND OWNER ISOLATION PASSED");
    }

    private static void patchValidation() {
        HistoricalFileReview edit = HistoricalFileReview.recorded(diff("old", "new"));
        require(edit.available() && !edit.fullContent(), "saved updates are labelled recorded hunks, not complete files");
        require(edit.before().contains("old") && !edit.before().contains("new"), "before must contain removed line only");
        require(edit.after().contains("new") && !edit.after().contains("old"), "after must contain added line only");
        String two = "@@ -3,2 +3,2 @@ context\n same\n-a\n+b\n@@ -10 +10 @@\n-c\n+d\n";
        require(HistoricalFileReview.recorded(two).available(), "separated hunks supported without reconstructing gaps");
        require(HistoricalFileReview.recorded("@@ -1 +1 @@\n---- header\n++++ header\n").before().contains("--- header"),
                "header-like SOURCE lines inside hunks must not disappear");
        require(HistoricalFileReview.recorded("@@ -1 +1 @@\r\n-a\r\n+b\r\n").available(), "CRLF diff accepted");
        require(HistoricalFileReview.recorded("@@ -1 +1 @@\n-a\n\\ No newline at end of file\n+b\n").available(), "EOF marker preserved");
        for (String invalid : List.of("", "@@ -1 +1 @@\n-a\n", "@@ -1 +1 @@\n-a\n+b\n+extra\n",
                "@@ -0 +1 @@\n-a\n+b\n", "@@ -1,2 +1 @@\n-a\n+b\n", "binary\0data")) {
            require(!HistoricalFileReview.recorded(invalid).available(), "malformed patch rejected: " + invalid);
        }
        require(!HistoricalFileReview.recorded(null).available(), "missing diff explicitly unavailable");
        require(!HistoricalFileReview.recorded("x".repeat(HistoricalFileReview.MAX_TEXT_CHARS + 1)).available(), "oversize diff rejected");
    }

    private static void immutableOperationsAndRestart() throws Exception {
        Path cwd = Files.createTempDirectory("history-snapshots-");
        Path cache = cwd.resolve("cache");
        FileChangeSupport changes = new FileChangeSupport();
        changes.setThreadCwd("T", cwd);
        changes.setHistoryDirectory(cache);
        Path file = cwd.resolve("file.txt");
        Files.writeString(file, "zero\n");
        operation(changes, "T", "turn-1", "same-id", "zero", "one", file);
        HistoricalChangeReference first = changes.reference("T", "turn-1", "same-id", new FileChangeRecord.File("file.txt", "update"), cwd);
        operation(changes, "T", "turn-2", "same-id", "one", "two", file);
        HistoricalChangeReference second = changes.reference("T", "turn-2", "same-id", new FileChangeRecord.File("file.txt", "update"), cwd);
        Files.writeString(file, "unrelated later manual edit\n");
        require(changes.savedReview(first).before().equals("zero\n") && changes.savedReview(first).after().equals("one\n"),
                "earlier action must not compare against a later turn or current disk");
        require(changes.savedReview(second).before().equals("one\n") && changes.savedReview(second).after().equals("two\n"),
                "second action has its own baseline");
        changes.acceptItem(event("T", "turn-1", "same-id", "completed", "zero", "one", "file.txt"));
        require(changes.savedReview(first).after().equals("one\n"), "replayed completion cannot overwrite an immutable review");
        changes.pendingHistoryWrites().join();
        Files.delete(file);
        FileChangeSupport restarted = new FileChangeSupport();
        restarted.setHistoryDirectory(cache);
        require(restarted.savedReview(first).after().equals("one\n"), "snapshot works after restart AND current file deletion");
        require(restarted.savedReview(second).after().equals("two\n"), "persisted identities are independent by turn");
        HistoricalFileReview legacy = FileChangeSupport.recordedReview(first, item("same-id", "completed", "file.txt", "update", diff("zero", "one")));
        require(legacy.available() && legacy.after().contains("one") && !legacy.fullContent(), "legacy history uses only its own recorded patch");
    }

    private static void concurrentOwners() throws Exception {
        Path a = Files.createTempDirectory("history-owner-a-");
        Path b = Files.createTempDirectory("history-owner-b-");
        Files.writeString(a.resolve("file.txt"), "A\n"); Files.writeString(b.resolve("file.txt"), "B\n");
        FileChangeSupport changes = new FileChangeSupport();
        changes.setThreadCwd("A", a); changes.setThreadCwd("B", b);
        changes.acceptItem(event("A", "turn", "item", "inProgress", "A", "AA", "file.txt"));
        changes.acceptItem(event("B", "turn", "item", "inProgress", "B", "BB", "file.txt"));
        Files.writeString(a.resolve("file.txt"), "AA\n"); Files.writeString(b.resolve("file.txt"), "BB\n");
        changes.acceptItem(event("A", "turn", "item", "completed", "A", "AA", "file.txt"));
        changes.acceptItem(event("B", "turn", "item", "completed", "B", "BB", "file.txt"));
        var ra = changes.reference("A", "turn", "item", new FileChangeRecord.File("file.txt", "update"), a);
        var rb = changes.reference("B", "turn", "item", new FileChangeRecord.File("file.txt", "update"), b);
        require(changes.savedReview(ra).before().equals("A\n"), "interleaved A originals must not be evicted by B item id");
        require(changes.savedReview(rb).before().equals("B\n"), "interleaved B originals must not use A snapshot");
        require(changes.forApproval(event("A", "turn", "item", "inProgress", "A", "AA", "file.txt")).changes().isEmpty(),
                "approval without itemId must not pick an arbitrary item");
    }

    private static void onePassRecordedOperation() throws Exception {
        Path cwd = Files.createTempDirectory("history-operation-index-");
        List<Map<String, Object>> changes = new java.util.ArrayList<>();
        for (int i = 0; i < 96; i++) {
            changes.add(Map.of("path", "src/ファイル" + i + ".txt", "kind", "update",
                    "diff", diff("before " + i, "after " + i)));
        }
        changes.add(Map.of("path", "src/./ファイル0.txt", "kind", "update",
                "diff", diff("unrelated old", "later alias")));
        changes.add(Map.of("path", "src/old.txt",
                "kind", Map.of("type", "update", "move_path", "src/new.txt"), "diff", diff("moved from", "moved to")));
        changes.add(Map.of("path", "src/new.txt", "kind", "update",
                "diff", diff("unverified before", "unverified after")));
        changes.add(Map.of("path", "src/./same.txt", "kind", Map.of("type", "update", "move_path", "src/same.txt"),
                "diff", diff("same path before", "same path after")));
        changes.add(Map.of("path", "src/empty.txt", "kind", Map.of("type", "add"), "diff", ""));
        int[] visits = { 0 };
        List<Map<String, Object>> observed = new java.util.AbstractList<>() {
            @Override public int size() { return changes.size(); }
            @Override public Map<String, Object> get(int index) {
                Map<String, Object> change = changes.get(index);
                visits[0]++;
                return change;
            }
        };
        FileChangeSupport store = new FileChangeSupport();
        String operation = "many";
        store.acceptHistoryTurns("thread", cwd, List.of(Map.of("id", "turn", "status", "completed",
                "items", List.of(Map.of("id", operation, "type", "fileChange", "status", "completed",
                        "changes", observed)))));
        require(visits[0] <= changes.size() * 2,
                "operation metadata and saved comparison must not re-scan the input for each file: " + visits[0]);

        java.util.function.Function<String, HistoricalFileReview> review = path -> store.savedReview(store.reference(
                "thread", "turn", operation, new FileChangeRecord.File(path, "update"), cwd));
        for (int i : List.of(0, 47, 95)) {
            HistoricalFileReview result = review.apply("src/ファイル" + i + ".txt");
            require(result != null && result.available() && !result.fullContent()
                    && result.before().contains("before " + i) && result.after().contains("after " + i)
                    && !result.after().contains("later alias"), "first normalized match must retain its own hunks");
        }
        require(review.apply("src/old.txt") == null && review.apply("src/new.txt") == null,
                "a move before a matching edit keeps both unverified comparisons unavailable");
        require(review.apply("src/same.txt").after().contains("same path after"),
                "normalized source and destination are the same file, not a move");
        HistoricalFileReview empty = review.apply("src/empty.txt");
        require(empty != null && empty.fullContent() && empty.before().isEmpty() && empty.after().isEmpty(),
                "a complete empty added file is distinct from a missing comparison");
    }

    private static void storedContent() {
        String content = "@@ -1 +1 @@\n-old\n+new\n";
        var added = HistoricalFileReview.recordedContent("add", content);
        require(added.before().isEmpty() && added.after().equals(content) && added.fullContent(),
                "added .patch file contents must not be mistaken for a patch to apply");
        var deleted = HistoricalFileReview.recordedContent("delete", "deleted\n");
        require(deleted.before().equals("deleted\n") && deleted.after().isEmpty(), "deleted contents do not depend on missing disk file");
        require(HistoricalFileReview.recordedContent("add", "").available(), "empty newly added file is a valid operation");
        var record = FileChangeRecord.fromItem(item("edit", "completed", "file.txt", Map.of("type", "add"), "hello\n"));
        require(record != null && record.files().get(0).marker().equals("A"), "tagged protocol kind preserves A marker");
        require(FileChangeRecord.fromItem(item("edit", "failed", "file.txt", "update", "")) == null, "failed edits are not published as completed changes");
    }

    private static void corruptCache() throws Exception {
        Path base = Files.createTempDirectory("history-cache-corrupt-");
        String key = HistoricalReviewStore.key("thread", "turn", "item", "/../../file");
        require(key.matches("[0-9a-f]{64}"), "untrusted identifiers cannot escape cache directory");
        Files.write(base.resolve(key + ".snapshot"), new byte[] { 0, 1, 2 });
        HistoricalReviewStore cache = new HistoricalReviewStore(); cache.setDirectory(base);
        require(cache.get(key) == null, "corrupt snapshot falls back safely instead of fake empty comparison");
    }

    private static void operation(FileChangeSupport changes, String thread, String turn, String id,
            String before, String after, Path path) throws Exception {
        changes.acceptItem(event(thread, turn, id, "inProgress", before, after, path.getFileName().toString()));
        Files.writeString(path, after + "\n");
        changes.acceptItem(event(thread, turn, id, "completed", before, after, path.getFileName().toString()));
    }
    private static Map<String, Object> event(String thread, String turn, String id, String status, String before, String after, String path) {
        return Map.of("threadId", thread, "turnId", turn, "item", item(id, status, path, "update", diff(before, after)));
    }
    private static Map<String, Object> item(String id, String status, String path, Object kind, String diff) {
        return Map.of("id", id, "type", "fileChange", "status", status, "changes", List.of(Map.of("path", path, "kind", kind, "diff", diff)));
    }
    private static String diff(String before, String after) { return "@@ -1 +1 @@\n-" + before + "\n+" + after + "\n"; }
    private static void require(boolean condition, String reason) { if (!condition) throw new AssertionError(reason); }
}
