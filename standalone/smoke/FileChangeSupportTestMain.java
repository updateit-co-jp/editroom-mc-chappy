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
        explicitResourceCharset();
        contentOverridesInheritedEncoding();
        liveMultipleTurnsAndThreadIsolation();
        historyBackfillAcrossPages();
        manyFilesInOneItem();
        evictedThreadIndex();
        System.out.println("THREAD CHANGED FILES REGRESSION PASSED");
    }

    private static void explicitResourceCharset() {
        var root = charsetResource(org.eclipse.core.resources.IWorkspaceRoot.class, "windows-31j", null);
        var project = charsetResource(org.eclipse.core.resources.IProject.class, "EUC-JP", root);
        var folder = charsetResource(org.eclipse.core.resources.IContainer.class, null, project);
        var file = charsetResource(org.eclipse.core.resources.IFile.class, null, folder);
        require("EUC-JP".equals(FileChangeSupport.explicitResourceCharset(file, new byte[0]).name()),
                "inherit the nearest explicitly configured folder/project");
        var own = charsetResource(org.eclipse.core.resources.IFile.class, "UTF-8", folder);
        require(java.nio.charset.StandardCharsets.UTF_8.equals(FileChangeSupport.explicitResourceCharset(own, new byte[0])),
                "file setting overrides project");
        var plain = charsetResource(org.eclipse.core.resources.IFile.class, null, root);
        require(FileChangeSupport.explicitResourceCharset(plain, new byte[0]) == null,
                "even a customized workspace default is a hint, not an explicit per-resource setting");
    }

    private static void contentOverridesInheritedEncoding() throws Exception {
        Path ws = Files.createTempDirectory("mc-resource-encoding-");
        Path dir = Files.createDirectories(ws.resolve("project"));
        var roots = List.of(new jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot("project", dir));
        var scope = new jp.updateit.editroom.mcchappy.core.ProjectScope(ws, roots, true, true, roots);
        var sjis = java.nio.charset.Charset.forName("windows-31j");
        var euc = java.nio.charset.Charset.forName("EUC-JP");
        var utf8 = java.nio.charset.StandardCharsets.UTF_8;
        var latin = java.nio.charset.StandardCharsets.ISO_8859_1;
        record Example(String name, java.nio.charset.Charset inherited, java.nio.charset.Charset hint,
                java.nio.charset.Charset actual, String prefix) {}
        for (var ex : List.of(
                new Example("a.xml", sjis, utf8, utf8, "<?xml version=\"1.0\" encoding=\"UTF-8\"?><a>名前"),
                new Example("b.xml", sjis, utf8, utf8, "<?xml version='1.0' encoding='UTF-8'?><a>日本語の設定"),
                new Example("c.xml", utf8, sjis, sjis, "<?xml version='1.0' encoding='windows-31j' standalone='yes'?><a>名前"),
                // Shift_JIS declarations commonly hold Windows-31J text; a declaration readable as ASCII is not UTF-16.
                new Example("strict.xml", utf8, utf8, java.nio.charset.Charset.forName("Shift_JIS"),
                        "<?xml version='1.0' encoding='Shift_JIS'?><a>波〜形"),
                new Example("f.xml", utf8, utf8, sjis, "<?xml version='1.0' encoding='Shift_JIS'?><a>名前①"),
                new Example("g.xml", utf8, sjis, utf8, "<?xml version='1.0' encoding='utf-16'?><a>名前"),
                new Example("d.txt", sjis, sjis, utf8, "\ufeff名前"),
                new Example("e.properties", euc, latin, euc, "name=名"))) {
            var parent = charsetResource(org.eclipse.core.resources.IProject.class, ex.inherited().name(), null);
            var resource = charsetResource(org.eclipse.core.resources.IFile.class, null, parent);
            java.util.function.BiFunction<Path, byte[], java.nio.charset.Charset> resolve =
                    (path, bytes) -> FileChangeSupport.explicitResourceCharset(resource, bytes);
            String data = ex.prefix() + " TODO\n";
            Path target = Files.write(dir.resolve(ex.name()), data.getBytes(ex.actual()));
            String name = "project/" + ex.name();
            var read = jp.updateit.editroom.mcchappy.core.WorkspaceReadTools.execute(scope, "read_file",
                    Map.of("path", name), path -> ex.hint(), resolve);
            require(Boolean.TRUE.equals(read.get("success")) && read.toString().contains(ex.prefix().replace("\ufeff", "")),
                    "wrong resource/read_file encoding for " + name + ": " + read);
            if (ex.name().equals("strict.xml")) require(read.toString().contains("encoding: Shift_JIS"),
                    "standard Shift_JIS must be identified without reinterpreting 0x8160");
            if (ex.name().equals("f.xml")) require(read.toString().contains("encoding: MS932"),
                    "identify Windows-31J when the bytes require Windows extensions");
            var edit = jp.updateit.editroom.mcchappy.core.WorkspaceEditTools.execute(scope, "edit_file",
                    Map.of("path", name, "edits", List.of(Map.of("oldText", "TODO", "newText", "日本語"))),
                    path -> ex.hint(), resolve);
            require(Boolean.TRUE.equals(edit.get("success"))
                    && java.util.Arrays.equals(Files.readAllBytes(target), data.replace("TODO", "日本語").getBytes(ex.actual())),
                    "resource/edit_file must preserve original bytes for " + name + ": " + edit);
        }
        var individual = charsetResource(org.eclipse.core.resources.IFile.class, sjis.name(), null);
        var r = dir.resolve("conflict.xml");
        byte[] conflict = "<?xml version='1.0' encoding='UTF-8'?><a>名前 TODO</a>".getBytes(utf8);
        Files.write(r, conflict);
        var rejected = jp.updateit.editroom.mcchappy.core.WorkspaceEditTools.execute(scope, "edit_file",
                Map.of("path", "project/conflict.xml", "edits", List.of(Map.of("oldText", "TODO", "newText", "日本語"))),
                path -> utf8, (path, bytes) -> FileChangeSupport.explicitResourceCharset(individual, bytes));
        require(Boolean.FALSE.equals(rejected.get("success")) && java.util.Arrays.equals(conflict, Files.readAllBytes(r)),
                "contradictory file metadata and XML must never silently produce mixed bytes");
        var strictFile = charsetResource(org.eclipse.core.resources.IFile.class, "Shift_JIS", null);
        byte[] extended = "<?xml version='1.0' encoding='Shift_JIS'?><a>① TODO</a>".getBytes(sjis);
        Files.write(r, extended);
        var refused = jp.updateit.editroom.mcchappy.core.WorkspaceEditTools.execute(scope, "edit_file",
                Map.of("path", "project/conflict.xml", "edits", List.of(Map.of("oldText", "TODO", "newText", "日本語"))),
                path -> sjis, (path, bytes) -> FileChangeSupport.explicitResourceCharset(strictFile, bytes));
        require(Boolean.FALSE.equals(refused.get("success")) && java.util.Arrays.equals(extended, Files.readAllBytes(r)),
                "an explicitly chosen Shift_JIS file must not silently edit Windows-only byte sequences");

    }

    private static <T> T charsetResource(Class<T> type, String explicit, org.eclipse.core.resources.IContainer parent) {
        Object resource = java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCharset", "getDefaultCharset" -> {
                        require(args != null && Boolean.FALSE.equals(args[0]), "do not consult implicit encodings");
                        yield explicit;
                    }
                    case "getParent" -> parent;
                    case "exists" -> true;
                    default -> throw new AssertionError("unexpected Eclipse lookup: " + method);
                });
        return type.cast(resource);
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
