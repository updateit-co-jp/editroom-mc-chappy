package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Cumulative, thread-isolated Changed Files regression tests (no Workbench required). */
public final class FileChangeSupportTestMain {
    private FileChangeSupportTestMain() {
    }

    public static void main(String[] args) throws Exception {
        liveMultipleTurnsAndThreadIsolation();
        historyBackfillAcrossPages();
        manyFilesInOneItem();
        evictedThreadIndex();
        System.out.println("THREAD CHANGED FILES REGRESSION PASSED");
    }

    private static void liveMultipleTurnsAndThreadIsolation() throws Exception {
        Path cwd = Files.createTempDirectory("codex-review-live-");
        FileChangeSupport reviews = new FileChangeSupport();
        reviews.setThreadCwd("thread-A", cwd);
        reviews.setThreadCwd("thread-B", cwd);
        Files.writeString(cwd.resolve("modified.txt"), "old\n");
        String diff = diff("modified.txt", "old", "new");
        item(reviews, "thread-A", "turn-1", "item-1", "modified.txt", "update", diff, () -> {
            Files.writeString(cwd.resolve("modified.txt"), "new\n");
        });
        require(reviews.reviewsForThread("thread-A").size() == 1, "first turn must list its modification");
        require(reviews.reviewsForThread("thread-A").get(0).marker().equals("M"), "modified marker");

        item(reviews, "thread-A", "turn-2", "item-2", "added.txt", "add",
                "--- /dev/null\n+++ b/added.txt\n@@ -0,0 +1 @@\n+new\n", () -> {
                    Files.writeString(cwd.resolve("added.txt"), "new\n");
                });
        require(reviews.reviewsForThread("thread-A").size() == 2,
                "later turn must not erase first turn's files");
        require(marker(reviews, "thread-A", "added.txt").equals("A"), "added marker");

        item(reviews, "thread-A", "turn-3", "item-3", "modified.txt", "delete",
                "--- a/modified.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-new\n", () -> {
                    Files.delete(cwd.resolve("modified.txt"));
                });
        require(reviews.reviewsForThread("thread-A").size() == 2,
                "same file touched in multiple turns must have one row");
        require(marker(reviews, "thread-A", "modified.txt").equals("D"),
                "modified-then-deleted marker must be D");
        require(reviews.reviewsForThread("thread-A").stream()
                        .filter(x -> x.path().equals("modified.txt")).findFirst().orElseThrow()
                        .before().equals("old\n"), "compare baseline must be earliest original");

        item(reviews, "thread-B", "turn-1", "item-1", "elsewhere.txt", "add", null, () -> {
            Files.writeString(cwd.resolve("elsewhere.txt"), "other\n");
        });
        require(reviews.reviewsForThread("thread-B").size() == 1,
                "item ids may be reused in different threads");
        require(reviews.reviewsForThread("thread-A").size() == 2,
                "thread B cannot contaminate thread A");

        Map<String, Object> replay = notification("thread-A", "turn-2", "item-2", "added.txt", "add", null,
                "completed");
        reviews.acceptItem(replay);
        require(reviews.reviewsForThread("thread-A").size() == 2, "replaying an item is idempotent");

        item(reviews, "thread-B", "turn-2", "item-1", "another.txt", "add", null, () -> {
            Files.writeString(cwd.resolve("another.txt"), "another\n");
        });
        require(reviews.reviewsForThread("thread-B").size() == 2,
                "item ids may also be reused in different turns");

        item(reviews, "thread-A", "turn-4", "item-4", "undo.txt", "add", null, () -> {
            Files.writeString(cwd.resolve("undo.txt"), "temporarily there\n");
        });
        item(reviews, "thread-A", "turn-5", "item-5", "undo.txt", "delete", null, () -> {
            Files.delete(cwd.resolve("undo.txt"));
        });
        require(reviews.reviewsForThread("thread-A").size() == 3,
                "adding then removing within a thread must remain in change history");
    }

    private static void historyBackfillAcrossPages() throws Exception {
        Path cwd = Files.createTempDirectory("codex-review-history-");
        Files.writeString(cwd.resolve("source.txt"), "final\n");
        Files.writeString(cwd.resolve("brand-new.txt"), "added\n");
        FileChangeSupport reviews = new FileChangeSupport();
        reviews.setThreadCwd("saved", cwd);

        FileChangeSupport.HistoryBuilder builder = new FileChangeSupport.HistoryBuilder(cwd);
        builder.appendPage(List.of(turn("old-turn", change("first", "source.txt", "update",
                diff("source.txt", "initial", "middle")))));
        builder.appendPage(List.of(turn("next-turn", change("second", "source.txt", "update",
                        diff("source.txt", "middle", "final")),
                change("third", "brand-new.txt", "add",
                        "--- /dev/null\n+++ b/brand-new.txt\n@@ -0,0 +1 @@\n+added\n"))));
        reviews.mergeHistory("saved", builder.finish());
        require(reviews.reviewsForThread("saved").size() == 2,
                "full paginated saved thread must include old and new files");
        require(marker(reviews, "saved", "source.txt").equals("M"), "history modified status");
        require(marker(reviews, "saved", "brand-new.txt").equals("A"), "history added status");
        var source = reviews.reviewsForThread("saved").stream()
                .filter(r -> r.path().equals("source.txt")).findFirst().orElseThrow();
        require(source.before().equals("initial\n") && source.after().equals("final\n"),
                "historical compare must reconstruct whole thread baseline and final state");

        // A new live turn after the backfill must preserve the earlier before.
        item(reviews, "saved", "third-turn", "fourth", "source.txt", "update",
                diff("source.txt", "final", "later"), () -> {
                    Files.writeString(cwd.resolve("source.txt"), "later\n");
                });
        source = reviews.reviewsForThread("saved").stream()
                .filter(r -> r.path().equals("source.txt")).findFirst().orElseThrow();
        require(source.before().equals("initial\n") && source.after().equals("later\n"),
                "live edits after history indexing must maintain earliest baseline");
        require(reviews.reviewsForThread("saved").size() == 2, "live edit must not duplicate file path");

        FileChangeSupport.HistoryBuilder old = new FileChangeSupport.HistoryBuilder(cwd);
        old.appendPage(List.of(turn("old-turn", change("first", "source.txt", "update",
                diff("source.txt", "initial", "middle")))));
        // Historic backfill arriving *after* live edits may not overwrite live after state.
        reviews.mergeHistory("saved", old.finish());
        source = reviews.reviewsForThread("saved").stream()
                .filter(r -> r.path().equals("source.txt")).findFirst().orElseThrow();
        require(source.after().equals("later\n"), "late backfill must not roll the UI backwards");
    }

    private static void manyFilesInOneItem() throws Exception {
        Path cwd = Files.createTempDirectory("codex-review-many-");
        FileChangeSupport reviews = new FileChangeSupport();
        reviews.setThreadCwd("large-thread", cwd);
        java.util.ArrayList<Map<String, Object>> changes = new java.util.ArrayList<>();
        for (int i = 0; i < 85; i++) {
            changes.add(Map.of("path", "large-" + i + ".txt", "kind", "add"));
        }
        Map<String, Object> entry = Map.of("type", "fileChange", "id", "big-edit",
                "status", "inProgress", "changes", changes);
        reviews.acceptItem(Map.of("threadId", "large-thread", "turnId", "big-turn", "item", entry));
        for (int i = 0; i < 85; i++) {
            Files.writeString(cwd.resolve("large-" + i + ".txt"), "created\n");
        }
        entry = Map.of("type", "fileChange", "id", "big-edit",
                "status", "completed", "changes", changes);
        reviews.acceptItem(Map.of("threadId", "large-thread", "turnId", "big-turn", "item", entry));
        require(reviews.reviewsForThread("large-thread").size() == 85,
                "more than 64 files in one completed item must all be listed");
        require(marker(reviews, "large-thread", "large-84.txt").equals("A"),
                "large item last file must retain its status");
    }

    private static void evictedThreadIndex() {
        FileChangeSupport reviews = new FileChangeSupport();
        FileChangeSupport.HistorySnapshot empty = new FileChangeSupport.HistoryBuilder(null).finish();
        for (int i = 0; i < 75; i++) {
            reviews.mergeHistory("thread-" + i, empty);
        }
        int evicted = 0;
        for (int i = 0; i < 75; i++) {
            if (!reviews.hasThreadIndex("thread-" + i)) evicted++;
        }
        require(evicted > 0, "bounded in-memory caches must identify an evicted thread for reload");
    }

    private static String marker(FileChangeSupport support, String thread, String path) {
        return support.reviewsForThread(thread).stream()
                .filter(review -> review.path().equals(path)).findFirst().orElseThrow().marker();
    }

    private static void item(FileChangeSupport support, String thread, String turn, String id,
            String path, String kind, String diff, CheckedAction action) throws Exception {
        support.acceptItem(notification(thread, turn, id, path, kind, diff, "inProgress"));
        action.run();
        support.acceptItem(notification(thread, turn, id, path, kind, diff, "completed"));
    }

    private static Map<String, Object> notification(String thread, String turn, String id,
            String path, String kind, String diff, String status) {
        return Map.of("threadId", thread, "turnId", turn,
                "item", change(id, path, kind, diff, status));
    }

    @SafeVarargs
    private static Map<String, Object> turn(String id, Map<String, Object>... entries) {
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        for (Map<String, Object> entry : entries) items.add(entry);
        return Map.of("id", id, "items", List.copyOf(items));
    }

    private static Map<String, Object> change(String id, String path, String kind, String diff) {
        return change(id, path, kind, diff, "completed");
    }

    private static Map<String, Object> change(String id, String path, String kind, String diff, String status) {
        Map<String, Object> entry = new java.util.LinkedHashMap<>();
        entry.put("path", path);
        entry.put("kind", kind);
        if (diff != null) entry.put("diff", diff);
        return Map.of("type", "fileChange", "id", id, "status", status, "changes", List.of(entry));
    }

    private static String diff(String path, String first, String last) {
        return "--- a/" + path + "\n+++ b/" + path + "\n@@ -1 +1 @@\n-" + first + "\n+" + last + "\n";
    }

    private static void require(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    @FunctionalInterface private interface CheckedAction {
        void run() throws Exception;
    }
}
