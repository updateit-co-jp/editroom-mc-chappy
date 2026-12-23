package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/** Rename metadata, saved contents and current-file isolation regressions. */
public final class RenameChangeAuditTestMain {
    private static final List<String> failures = new ArrayList<>();
    private RenameChangeAuditTestMain() { }
    @FunctionalInterface private interface Checked { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        check("move metadata retains D(source) and A(destination)", RenameChangeAuditTestMain::metadata);
        check("compact completion preserves verified rename snapshots", RenameChangeAuditTestMain::compactCompletion);
        check("earlier source/later destination edits compose per path", RenameChangeAuditTestMain::cumulativePaths);
        check("history-only rename never borrows current full contents", RenameChangeAuditTestMain::historyOnly);
        check("post-mutation patch update cannot invent an original snapshot", RenameChangeAuditTestMain::postMutation);
        check("empty-file pure rename retains both valid full snapshots", RenameChangeAuditTestMain::emptyRename);
        check("pre-existing destination is not claimed to have been empty", RenameChangeAuditTestMain::existingDestination);
        check("aggregate rename retains both paths without fictitious add contents", RenameChangeAuditTestMain::aggregateRename);
        check("explicit cancelled move clears pending destination metadata", RenameChangeAuditTestMain::cancelledMove);
        if (!failures.isEmpty()) throw new AssertionError(failures.size() + " rename regressions: " + String.join("; ", failures));
        System.out.println("RENAME CHANGE AUDIT: 9 SCENARIOS PASSED");
    }

    private static void metadata() {
        FileChangeRecord files = FileChangeRecord.fromItem(item("edit", "completed", move("old", "new")));
        require(files != null && files.files().size() == 2, "item must list both changed paths");
        require(files.files().get(0).path().equals("old.txt") && files.files().get(0).marker().equals("D"), "source is deleted");
        require(files.files().get(1).path().equals("new.txt") && files.files().get(1).marker().equals("A"), "destination is added");
    }

    private static void compactCompletion() throws Exception {
        Path cwd = Files.createTempDirectory("rename-compact-");
        Files.writeString(cwd.resolve("old.txt"), "old\n");
        FileChangeSupport changes = support(cwd); changes.setHistoryDirectory(cwd.resolve("cache")); changes.startTurn("thread", "turn", cwd);
        changes.acceptEvent("item/fileChange/patchUpdated", Map.of("threadId", "thread", "turnId", "turn", "itemId", "edit", "changes", List.of(move("old", "new"))));
        FileChangeSupport.ChangeSet approval = changes.forApproval(Map.of("threadId", "thread", "turnId", "turn", "itemId", "edit"));
        require(approval.resolvedPaths(cwd).containsAll(List.of(cwd.resolve("old.txt"), cwd.resolve("new.txt"))), "both paths are included in approval scope checks");
        Files.delete(cwd.resolve("old.txt")); Files.writeString(cwd.resolve("new.txt"), "new\n");
        changes.acceptEvent("item/completed", event("turn", item("edit", "completed", Map.of("path", "old.txt", "kind", Map.of("type", "update")))));
        changes.completeTurn("thread", "turn"); changes.pendingHistoryWrites().join();
        require(changes.filesForTurn("thread", "turn").files().size() == 2, "compact completion retains move association");
        full(changes.turnReview(ref(changes, cwd, "turn", "old.txt", "delete")), "old\n", "");
        full(changes.turnReview(ref(changes, cwd, "turn", "new.txt", "add")), "", "new\n");
        Files.writeString(cwd.resolve("new.txt"), "later unrelated edit\n");
        changes.acceptHistoryTurns("thread", cwd, List.of(Map.of("id", "turn", "status", "completed", "items", List.of(item("edit", "completed", move("old", "new"))))));
        full(changes.turnReview(ref(changes, cwd, "turn", "new.txt", "add")), "", "new\n");
        changes.pendingHistoryWrites().join();
        FileChangeSupport restored = support(cwd); restored.setHistoryDirectory(cwd.resolve("cache")); restored.restoreTurnHistory("thread", cwd);
        require(restored.filesForTurn("thread", "turn").files().size() == 2, "restart restores both renamed paths");
        full(restored.turnReview(ref(restored, cwd, "turn", "old.txt", "delete")), "old\n", "");
        full(restored.turnReview(ref(restored, cwd, "turn", "new.txt", "add")), "", "new\n");
    }

    private static void cumulativePaths() throws Exception {
        Path cwd = Files.createTempDirectory("rename-cumulative-"); FileChangeSupport changes = support(cwd);
        Files.writeString(cwd.resolve("old.txt"), "original\n");
        edit(changes, cwd, "first", "old.txt", "original", "old");
        changes.startTurn("thread", "move", cwd);
        changes.acceptEvent("item/started", event("move", item("rename", "inProgress", move("old", "new"))));
        Files.delete(cwd.resolve("old.txt")); Files.writeString(cwd.resolve("new.txt"), "new\n");
        changes.acceptEvent("item/completed", event("move", item("rename", "completed", move("old", "new"))));
        // A native aggregate spans different filenames; it must not replace new-path before="" with old-path text.
        changes.acceptTurnDiff(Map.of("threadId", "thread", "turnId", "move", "diff", renamedDiff("old", "new")));
        changes.completeTurn("thread", "move"); changes.pendingHistoryWrites().join();
        edit(changes, cwd, "last", "new.txt", "new", "final");
        changes.completeHistoryLoad("thread"); changes.pendingHistoryWrites().join();
        full(changes.threadReview("thread", cwd.resolve("old.txt")), "original\n", "");
        full(changes.threadReview("thread", cwd.resolve("new.txt")), "", "final\n");
        var rows = changes.reviewsForThread("thread");
        require(rows.size() == 2 && rows.stream().anyMatch(row -> row.path().equals("old.txt") && row.marker().equals("D"))
                && rows.stream().anyMatch(row -> row.path().equals("new.txt") && row.marker().equals("A")), "cumulative A/D markers follow filesystem paths");
    }

    private static void historyOnly() throws Exception {
        Path cwd = Files.createTempDirectory("rename-history-"); FileChangeSupport changes = support(cwd);
        Files.writeString(cwd.resolve("new.txt"), "today only, never saved by the rename\n");
        changes.acceptHistoryTurns("thread", cwd, List.of(Map.of("id", "turn", "status", "completed", "items", List.of(item("edit", "completed", move("old", "new"))))));
        changes.completeHistoryLoad("thread"); changes.pendingHistoryWrites().join();
        require(changes.filesForTurn("thread", "turn").files().size() == 2 && changes.reviewsForThread("thread").size() == 2, "history-only recovery lists both paths");
        unavailable(changes.turnReview(ref(changes, cwd, "turn", "old.txt", "delete")));
        unavailable(changes.turnReview(ref(changes, cwd, "turn", "new.txt", "add")));
    }

    private static void postMutation() throws Exception {
        Path cwd = Files.createTempDirectory("rename-late-update-"); FileChangeSupport changes = support(cwd);
        Files.writeString(cwd.resolve("new.txt"), "new\n"); changes.startTurn("thread", "turn", cwd);
        changes.acceptEvent("item/fileChange/patchUpdated", Map.of("threadId", "thread", "turnId", "turn", "itemId", "edit", "changes", List.of(move("old", "new"))));
        changes.acceptEvent("item/completed", event("turn", Map.of("type", "fileChange", "id", "edit", "changes", List.of())));
        require(changes.filesForTurn("thread", "turn").files().size() == 2, "late patch update retains both paths");
        unavailable(changes.turnReview(ref(changes, cwd, "turn", "old.txt", "delete")));
        unavailable(changes.turnReview(ref(changes, cwd, "turn", "new.txt", "add")));
    }

    private static void emptyRename() throws Exception {
        Path cwd = Files.createTempDirectory("rename-empty-"); FileChangeSupport changes = support(cwd);
        Files.writeString(cwd.resolve("old.txt"), ""); changes.startTurn("thread", "turn", cwd);
        Map<String, Object> move = Map.of("path", "old.txt", "kind", Map.of("type", "update", "move_path", "new.txt"), "diff", "");
        changes.acceptEvent("item/started", event("turn", item("edit", "inProgress", move)));
        Files.move(cwd.resolve("old.txt"), cwd.resolve("new.txt"));
        changes.acceptEvent("item/completed", event("turn", item("edit", "completed", move)));
        require(changes.filesForTurn("thread", "turn").files().size() == 2, "empty moved file still counts as two paths");
        full(changes.turnReview(ref(changes, cwd, "turn", "old.txt", "delete")), "", "");
        full(changes.turnReview(ref(changes, cwd, "turn", "new.txt", "add")), "", "");
    }

    private static void existingDestination() throws Exception {
        Path cwd = Files.createTempDirectory("rename-overwrite-"); FileChangeSupport changes = support(cwd);
        Files.writeString(cwd.resolve("old.txt"), "old\n"); Files.writeString(cwd.resolve("new.txt"), "pre-existing\n"); changes.startTurn("thread", "turn", cwd);
        changes.acceptEvent("item/started", event("turn", item("edit", "inProgress", move("old", "new"))));
        Files.delete(cwd.resolve("old.txt")); Files.writeString(cwd.resolve("new.txt"), "new\n");
        changes.acceptEvent("item/completed", event("turn", item("edit", "completed", move("old", "new"))));
        unavailable(changes.turnReview(ref(changes, cwd, "turn", "new.txt", "add")));
    }

    private static void aggregateRename() throws Exception {
        var parts = TurnFileChanges.splitDiff(renamedDiff("old", "new"));
        require(parts.size() == 2 && parts.get(0).path().equals("old.txt") && parts.get(0).kind().equals("delete")
                && parts.get(1).path().equals("new.txt") && parts.get(1).kind().equals("add"), "rename header and first --- are one section with two paths");
        Path cwd = Files.createTempDirectory("rename-aggregate-"); FileChangeSupport changes = support(cwd);
        changes.acceptTurnDiff(Map.of("threadId", "thread", "turnId", "turn", "diff", renamedDiff("old", "new")));
        require(changes.filesForTurn("thread", "turn").files().size() == 2, "aggregate-only rename retains both paths");
        unavailable(changes.turnReview(ref(changes, cwd, "turn", "old.txt", "delete")));
        unavailable(changes.turnReview(ref(changes, cwd, "turn", "new.txt", "add")));
    }

    private static void cancelledMove() throws Exception {
        Path cwd = Files.createTempDirectory("rename-cancelled-"); FileChangeSupport changes = support(cwd);
        Files.writeString(cwd.resolve("old.txt"), "old\n"); changes.startTurn("thread", "turn", cwd);
        changes.acceptEvent("item/started", event("turn", item("edit", "inProgress", move("old", "new"))));
        LinkedHashMap<String,Object> kind = new LinkedHashMap<>(); kind.put("type", "update"); kind.put("move_path", null);
        Map<String,Object> update = Map.of("path", "old.txt", "kind", kind, "diff", patch("old", "changed"));
        changes.acceptEvent("item/started", event("turn", item("edit", "inProgress", update)));
        Files.writeString(cwd.resolve("old.txt"), "changed\n");
        changes.acceptEvent("item/completed", event("turn", item("edit", "completed", update)));
        require(changes.filesForTurn("thread", "turn").files().size() == 1, "explicit move_path=null removes the unused destination");
        full(changes.turnReview(ref(changes, cwd, "turn", "old.txt", "update")), "old\n", "changed\n");
    }

    private static void edit(FileChangeSupport changes, Path cwd, String turn, String path, String before, String after) throws Exception {
        changes.startTurn("thread", turn, cwd);
        Map<String,Object> change = Map.of("path", path, "kind", Map.of("type", "update"), "diff", patch(before, after));
        changes.acceptEvent("item/started", event(turn, item(turn, "inProgress", change)));
        Files.writeString(cwd.resolve(path), after + "\n");
        changes.acceptEvent("item/completed", event(turn, item(turn, "completed", change)));
        changes.completeTurn("thread", turn); changes.pendingHistoryWrites().join();
    }
    private static FileChangeSupport support(Path cwd) { FileChangeSupport changes = new FileChangeSupport(); changes.setThreadCwd("thread", cwd); return changes; }
    private static HistoricalChangeReference ref(FileChangeSupport changes, Path cwd, String turn, String path, String kind) { return changes.reference("thread", turn, TurnFileChanges.SUMMARY_ID, new FileChangeRecord.File(path, kind), cwd); }
    private static Map<String,Object> move(String before, String after) { return Map.of("path", "old.txt", "kind", Map.of("type", "update", "move_path", "new.txt"), "diff", patch(before, after)); }
    private static Map<String,Object> item(String id, String status, Map<String,Object> change) { return Map.of("id", id, "type", "fileChange", "status", status, "changes", List.of(change)); }
    private static Map<String,Object> event(String turn, Map<String,Object> item) { return Map.of("threadId", "thread", "turnId", turn, "item", item); }
    private static String patch(String before, String after) { return "@@ -1 +1 @@\n-" + before + "\n+" + after + "\n"; }
    private static String renamedDiff(String before, String after) { return "diff --git a/old.txt b/new.txt\nsimilarity index 50%\nrename from old.txt\nrename to new.txt\n--- a/old.txt\n+++ b/new.txt\n" + patch(before, after); }
    private static void full(HistoricalFileReview review, String before, String after) { require(review != null && review.available() && review.fullContent() && review.before().equals(before) && review.after().equals(after), "expected saved full endpoints " + quoted(before) + " -> " + quoted(after) + "; got " + review); }
    private static void unavailable(HistoricalFileReview review) { require(review == null || !review.available(), "partial rename must not claim complete per-path contents: " + review); }
    private static String quoted(String text) { return text.replace("\r", "\\r").replace("\n", "\\n"); }
    private static void check(String label, Checked test) { try { test.run(); System.out.println("PASS " + label); } catch (Exception | AssertionError error) { failures.add(label + ": " + error.getMessage()); System.out.println("FAIL " + label + ": " + error.getMessage()); } }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
