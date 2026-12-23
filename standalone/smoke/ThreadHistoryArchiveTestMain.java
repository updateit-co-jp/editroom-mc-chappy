package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class ThreadHistoryArchiveTestMain {
    private ThreadHistoryArchiveTestMain() { }

    public static void main(String[] args) throws Exception {
        verifyReplayPages();
        verifyMetadataWhileAppending();
        verifyProgressCounts();
        verifyConversationPages();
        verifyReadAheadSearch();
        ThreadHistoryArchive closed;
        try (ThreadHistoryArchive archive = new ThreadHistoryArchive()) {
            String longOutput = "x".repeat(ThreadHistoryArchive.PAGE_CHARS * 2) + "NEEDLE_LATE";
            archive.append(new ThreadDetailsPage(List.of(
                    turn("t1", "completed", 1_700_000_000L, user("  NPE を\n修正して  "), agent("Fixed NullPointer")),
                    turn("t2", "interrupted", null, user("ビルド"), command("mvn test", longOutput))), "c1"));
            // Item-paged history continues t2 on the next server page.
            archive.append(new ThreadDetailsPage(List.of(
                    Map.of("id", "t2", "items", List.of(agent("second part nullpointer")))), null, true));
            archive.append(new ThreadDetailsPage(List.of(
                    turn("t3", null, null, user("x".repeat(200)))), null));

            List<ThreadHistoryArchive.TurnSummary> turns = archive.turns();
            require(turns.size() == 3, "one entry per request: " + turns);
            require(turns.get(0).preview().equals("NPE を 修正して"), "preview must be single-line and trimmed");
            require(turns.get(0).status().equals("completed") && turns.get(0).startedAtMillis() == 1_700_000_000_000L,
                    "server status and seconds timestamp");
            require(turns.get(1).ordinal() == 2 && turns.get(1).itemCount() == 3 && turns.get(1).pageCount() >= 3,
                    "continuation must stay in the same request: " + turns.get(1));
            require(turns.get(2).status().isEmpty() && turns.get(2).startedAtMillis() == 0,
                    "missing values must not be guessed");
            require(turns.get(2).preview().length() == ThreadHistoryArchive.PREVIEW_CHARS + 1,
                    "preview must be bounded");

            ThreadHistoryArchive.SearchResult hits = archive.search("nullpointer", () -> false);
            require(hits.hits().size() == 2 && !hits.truncated() && !hits.cancelled(), "case-insensitive search: " + hits);
            require(hits.hits().get(0).turnId().equals("t1") && hits.hits().get(1).turnId().equals("t2"),
                    "hits in chronological order");
            ThreadHistoryArchive.SearchHit hit = hits.hits().get(1);
            String page = archive.read(hit.turnId(), hit.page());
            require(page.substring(hit.offset(), hit.offset() + hit.length()).equalsIgnoreCase("nullpointer"),
                    "hit offset must address the stored page");
            require(archive.search("NEEDLE_LATE", () -> false).hits().size() == 1,
                    "tool output beyond the first page must be searchable");

            // Item index: kinds, titles and positions in both the full pages and the digest.
            List<ThreadHistoryArchive.ItemRef> items = archive.items("t2");
            require(items.size() == 3 && items.get(0).kind().equals("userMessage")
                    && items.get(1).kind().equals("commandExecution") && items.get(2).kind().equals("agentMessage"),
                    "one entry per item, continuation included: " + items);
            require(items.get(1).title().equals("mvn test") && items.get(1).folded() && !items.get(0).folded()
                    && !items.get(2).folded(), "command title; only long tool output is folded");
            for (ThreadHistoryArchive.ItemRef item : items) {
                String full = archive.read("t2", item.page());
                String digest = archive.read("t2", item.digestPage(), true);
                String expected = item.index() == 0 ? "You:" : item.index() == 2 ? "Codex:" : null;
                if (expected != null) {
                    require(full.startsWith(expected, item.offset()) && digest.startsWith(expected, item.digestOffset()),
                            "item positions must address its text: " + item);
                }
            }
            require(turns.get(1).digestPageCount() < turns.get(1).pageCount(), "digest is shorter than the full text");
            // Each server page of an item-paged request starts a new stored page.
            StringBuilder digestText = new StringBuilder();
            for (int part = 0; part < turns.get(1).digestPageCount(); part++) digestText.append(archive.read("t2", part, true));
            String digest = digestText.toString();
            require(digest.contains("⋯ +") && !digest.contains("NEEDLE_LATE")
                    && digest.contains("second part nullpointer"), "folded digest keeps text items whole");
            ThreadHistoryArchive.SearchHit late = archive.search("NEEDLE_LATE", () -> false).hits().get(0);
            require(late.item() == 1 && late.itemKind().equals("commandExecution"), "hit names its item: " + late);
            require(archive.search("Turn t2", () -> false).hits().get(0).item() == -1, "header match has no item");
            require(archive.items("missing").isEmpty(), "unknown request has no items");
            String shortTool = "Tool:\nok\n\n";
            require(ThreadHistoryArchive.fold("mcpToolCall", shortTool) == shortTool
                    && ThreadHistoryArchive.fold("agentMessage", "x\n".repeat(500)).length() == 1_000,
                    "short tools and conversation text are never folded");

            // A match split across two stored pages is still found.
            String boundary = "y".repeat(ThreadHistoryArchive.PAGE_CHARS - 100);
            archive.append(new ThreadDetailsPage(List.of(turn("t4", "completed", null,
                    agent(boundary + "SPLIT" + "MATCH"))), null));
            require(archive.search("splitmatch", () -> false).hits().size() == 1, "page-boundary match");

            archive.append(new ThreadDetailsPage(List.of(turn("unicode", "completed", null,
                    agent("İ unrelated ASCII TARGET"))), null));
            require(archive.search("target", () -> false).hits().size() == 1,
                    "case-insensitive matching must survive length-changing Unicode lowercase elsewhere");

            archive.append(new ThreadDetailsPage(List.of(turn("long", "completed", null,
                    agent("a".repeat(ThreadHistoryArchive.PAGE_CHARS * 3) + "THE_END"))), null));
            String first = archive.read("long", 0);
            String second = archive.read("long", 1);
            String third = archive.read("long", 2);
            String acrossThree = first.substring(first.length() - 10) + second + third.substring(0, 10);
            require(archive.search(acrossThree, () -> false).hits().stream()
                    .anyMatch(found -> found.turnId().equals("long") && found.page() == 0),
                    "search must find queries spanning more than two pages");

            require(archive.search("nullpointer", () -> true).cancelled(), "search must be cancellable");
            require(archive.search("  ", () -> false).hits().isEmpty(), "blank query");

            StringBuilder many = new StringBuilder();
            for (int i = 0; i < ThreadHistoryArchive.MAX_HITS + 20; i++) many.append("hit ");
            archive.append(new ThreadDetailsPage(List.of(turn("t5", "completed", null, agent(many.toString()))), null));
            require(archive.search("hit", () -> false).truncated(), "hit limit must be reported");

            require(ThreadHistoryArchive.excerpt("a".repeat(200) + "Q" + "b".repeat(200), 200, 1).startsWith("…")
                    && ThreadHistoryArchive.excerpt("abcQdef", 3, 1).equals("abcQdef"), "excerpt bounds");
            closed = archive;
        }
        try {
            closed.read("t1", 0);
            throw new AssertionError("a closed archive must not serve pages");
        } catch (java.io.IOException expected) { }
        verifySharedDigestPages();
        System.out.println("THREAD HISTORY ARCHIVE TESTS PASSED");
    }

    private static void verifyReadAheadSearch() throws Exception {
        try (var archive = new ThreadHistoryArchive()) {
            StringBuilder log = new StringBuilder();
            for (int index = 0; log.length() < 2 * ThreadHistoryArchive.PAGE_CHARS + 100; index++) {
                log.append("記録").append(index).append(" 🚀 build output\n");
            }
            archive.append(new ThreadDetailsPage(List.of(
                    turn("paged", "completed", null, agent(log + "\n完了✓")),
                    turn("next-turn", "completed", null, agent("完了✓"))), null));
            require(archive.turn("paged").pageCount() == 3 && archive.turn("next-turn").pageCount() == 1,
                    "use both a multi-page and a single-page turn");

            String first = archive.read("paged", 0);
            String second = archive.read("paged", 1);
            String third = archive.read("paged", 2);
            int offset = first.length() - 56;
            if (Character.isLowSurrogate(first.charAt(offset))) offset--;
            String acrossTwo = first.substring(offset) + second.substring(0, 32);
            String acrossThree = first.substring(offset) + second + third.substring(0, 32);
            for (String query : List.of(acrossTwo, acrossThree)) {
                var result = archive.search(query.toUpperCase(java.util.Locale.ROOT), () -> false);
                require(!result.cancelled() && !result.truncated() && result.hits().size() == 1,
                        "case-insensitive query must cross stored page boundaries");
                var hit = result.hits().getFirst();
                require(hit.turnId().equals("paged") && hit.page() == 0 && hit.offset() == offset
                        && hit.length() == query.length() && hit.itemKind().equals("agentMessage")
                        && hit.excerpt().contains("build output"),
                        "boundary match must retain its original position, item and excerpt");
            }
            var oneCharacter = archive.search("✓", () -> false).hits();
            require(oneCharacter.size() == 2 && oneCharacter.get(0).turnId().equals("paged")
                    && oneCharacter.get(0).page() == 2 && oneCharacter.get(1).turnId().equals("next-turn")
                    && oneCharacter.get(1).page() == 0, "same text must be found on the final page and next turn");
            var last = archive.search("完了✓", () -> false).hits();
            require(last.size() == 2 && last.get(0).offset() + "完了✓".length() <= third.length()
                    && third.startsWith("完了✓", last.get(0).offset()) && last.get(1).page() == 0,
                    "a reused page must still participate fully in the next iteration");
        }
    }

    private static void verifyReplayPages() throws Exception {
        String prompt = "見積もり😀 " + "長".repeat(ThreadHistoryArchive.PAGE_CHARS - 64) + "末尾📝";
        String input = new ProjectScope(null, List.of(), false).augment(prompt);
        String quote = "例: <codex-eclipse-project-scope>自分の文章</codex-eclipse-project-scope>";
        var full = turn("same", "completed", null, user(input), agent(quote));
        var projected = turn("same", "completed", null, user(ThreadTranscriptFormatter.visibleUserText(input)), agent(quote));
        var page = new ThreadDetailsPage(List.of(turn("unmodified", null, null, user("before")), full), null);
        try (var replay = new ThreadHistoryArchive(true)) {
            replay.append(page, source -> source == full ? projected : source);
            var source = replay.original();
            require(replay.read("unmodified", 0).equals(source.read("unmodified", 0)), "unchanged message");
            require(replay.search("Read access:", () -> false).hits().isEmpty()
                    && source.search("Read access:", () -> false).hits().size() == 1, "separate search targets");
            for (var view : List.of(replay, source)) {
                require(view.search(quote, () -> false).hits().size() == 1, "quoted tags are searchable");
                var hit = view.search("末尾📝", () -> false).hits().getFirst();
                require(view.read("same", hit.page()).startsWith("末尾📝", hit.offset()), "exact Unicode offset");
                var answer = view.items("same").getLast();
                require(view.read("same", answer.page()).startsWith("Codex:", answer.offset()), "answer offset");
            }
            var continuation = new ThreadDetailsPage(List.of(turn("unmodified", null, null, user(input))), null, true);
            replay.append(continuation, t -> turn("unmodified", null, null, user("after")));
            require(replay.read("unmodified", 1).contains("after")
                    && source.read("unmodified", 1).contains(prompt.substring(0, 80)), "independent later pages");
        }
    }

    private static void verifyConversationPages() throws Exception {
        try (var archive = new ThreadHistoryArchive()) {
            String input = "  [Attachment] Not JSON\nCodex:\n   ";
            String answer = "~~~java\nint n = 1;\n~~~";
            var prompt = Map.of("type", "userMessage", "content", List.of(
                    Map.of("type", "text", "text", input), Map.of("type", "image", "url", "sample")));
            var items = List.of(prompt, command("echo", "Codex:\n~~~tool\n" + "X".repeat(2_000)),
                    Map.of("type", "plan", "text", "plan"), agent(answer));
            archive.append(new ThreadDetailsPage(List.of(Map.of("id", "mixed", "items", items)), null));
            for (boolean digest : new boolean[] { false, true }) {
                var page = archive.readConversation("mixed", 0, digest);
                require(page.original().equals(archive.read("mixed", 0, digest)), "raw content unchanged");
                var parts = page.parts();
                require(parts.size() == 5 && parts.get(0).markdown() && parts.get(0).text().equals(input),
                        "a marker in the message must not be read as metadata");
                require(!parts.get(1).markdown() && parts.get(1).text().contains("sample")
                        && !parts.get(2).markdown() && parts.get(2).text().contains("⋯ +") == digest,
                        "attachments and tool output remain literal");
                require(parts.get(3).markdown() && parts.get(3).kind().equals("plan")
                        && parts.get(4).markdown() && parts.get(4).text().equals(answer),
                        "all message bodies after a long tool item");
                var ref = archive.items("mixed").getLast();
                require(parts.get(4).offset() == (digest ? ref.digestOffset() : ref.offset()), "item jump position");
            }
            archive.append(new ThreadDetailsPage(List.of(turn("big", null, null,
                    agent("~~~java\n" + "字".repeat(ThreadHistoryArchive.PAGE_CHARS) + "\n~~~"), agent(answer))), null));
            var image = Map.of("type", "userMessage", "content", List.of(Map.of("type", "image", "url", "photo")));
            archive.append(new ThreadDetailsPage(List.of(turn("image", null, null, image, agent(answer))), null));
            var media = archive.readConversation("image", 0, false).parts();
            require(media.size() == 2 && !media.getFirst().markdown() && media.getFirst().text().contains("photo")
                    && media.getLast().markdown(), "an attachment alone has no empty copyable message");
            var first = archive.readConversation("big", 0, false).parts().getFirst();
            var next = archive.readConversation("big", 1, false).parts();
            require(!first.markdown() && !next.getFirst().markdown()
                    && next.getLast().markdown() && next.getLast().text().equals(answer),
                    "a split fence cannot swallow the next message");
        }
    }

    private static void verifyProgressCounts() throws Exception {
        var archive = new ThreadHistoryArchive();
        try (archive) {
            require(archive.progress().equals(new ThreadHistoryArchive.Progress(0, 0)), "empty progress");
            archive.append(new ThreadDetailsPage(List.of(
                    turn("a", null, null, user("question")),
                    turn("b", null, null, command("build", "x".repeat(ThreadHistoryArchive.PAGE_CHARS * 3)))),
                    "more"));
            var first = archive.progress();
            require(first.turnCount() == 2 && first.pageCount() == archive.turns().stream()
                    .mapToInt(ThreadHistoryArchive.TurnSummary::pageCount).sum(), "unabridged count only");
            archive.append(new ThreadDetailsPage(List.of(
                    Map.of("id", "b", "items", List.of(agent("continued")))), null, true));
            var next = archive.progress();
            require(next.turnCount() == first.turnCount() && next.pageCount() == first.pageCount() + 1,
                    "continuation must not count as a new turn");
        }
        require(archive.progress().equals(new ThreadHistoryArchive.Progress(0, 0)), "closed progress");
    }

    private static void verifyMetadataWhileAppending() throws Exception {
        try (var archive = new ThreadHistoryArchive(); var workers = Executors.newFixedThreadPool(2)) {
            archive.append(new ThreadDetailsPage(List.of(turn("first", null, null, user("Existing"))), null));
            var preparing = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            @SuppressWarnings("serial")
            var pending = new LinkedHashMap<String, Object>(turn("first", null, null, agent("New"))) {
                @Override public Object get(Object key) {
                    if ("items".equals(key)) {
                        preparing.countDown();
                        try { release.await(); }
                        catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(error);
                        }
                    }
                    return super.get(key);
                }
            };
            var writer = workers.submit(() -> archive.append(new ThreadDetailsPage(List.of(pending), null)));
            try {
                require(preparing.await(3, TimeUnit.SECONDS), "append must reach page preparation");
                var metadata = workers.submit(() -> List.of(archive.turns().getFirst().itemCount(),
                        archive.turn("first").itemCount(), archive.items("first").size()));
                require(metadata.get(3, TimeUnit.SECONDS).equals(List.of(1, 1, 1)),
                        "metadata must return the previous committed turn without waiting");
            } finally {
                release.countDown();
                writer.get(3, TimeUnit.SECONDS);
            }
            require(archive.turns().getFirst().itemCount() == 2 && archive.items("first").size() == 2
                    && archive.read("first", 1).contains("New"),
                    "finished page and item metadata must become visible together");
        }
    }

    private static void verifySharedDigestPages() throws Exception {
        var directoryField = ThreadHistoryArchive.class.getDeclaredField("directory");
        directoryField.setAccessible(true);
        try (var other = new ThreadHistoryArchive()) {
            Path otherDirectory = (Path) directoryField.get(other);
            Path directory;
            try (var archive = new ThreadHistoryArchive()) {
                directory = (Path) directoryField.get(archive);
                archive.append(new ThreadDetailsPage(List.of(turn("same", "completed", null,
                        command("build", "build line\n".repeat(ThreadHistoryArchive.PAGE_CHARS)))), "next"));
                var first = archive.turn("same");
                require(first.pageCount() > first.digestPageCount(), "long command must produce different offsets");
                String answer = "続きの回答🚀\n".repeat(ThreadHistoryArchive.PAGE_CHARS / 4) + "FINAL_ANSWER";
                archive.append(new ThreadDetailsPage(List.of(turn("same", "completed", null, agent(answer))), null, true));
                var last = archive.turn("same");
                int appended = last.pageCount() - first.pageCount();
                require(appended > 1 && appended == last.digestPageCount() - first.digestPageCount(),
                        "same number of continuation pages in both views");
                try (var files = Files.list(directory)) {
                    require(files.count() == last.pageCount() + first.digestPageCount(),
                            "write unchanged bytes once, but keep separate files for folded items");
                }
                for (int i = 0; i < appended; i++) {
                    require(archive.readConversation("same", first.pageCount() + i, false).equals(
                            archive.readConversation("same", first.digestPageCount() + i, true)),
                            "original text, Markdown parts and local offsets must be equal");
                }
                var item = archive.items("same").getLast();
                require(item.page() == first.pageCount() && item.digestPage() == first.digestPageCount()
                        && item.offset() == 0 && item.digestOffset() == 0, "separate logical offsets across folded pages");
                require(archive.search("FINAL_ANSWER", () -> false).hits().getFirst().item() == item.index(),
                        "search still uses complete text and item positions");
                other.append(new ThreadDetailsPage(List.of(turn("same", "completed", null, agent("別の履歴です。"))), null));
            }
            require(!Files.exists(directory) && Files.isDirectory(otherDirectory)
                    && other.read("same", 0, true).contains("別の履歴です。"), "other archives remain independent");
        }
    }

    private static Map<String, Object> turn(String id, String status, Long started, Map<?, ?>... items) {
        java.util.LinkedHashMap<String, Object> turn = new java.util.LinkedHashMap<>();
        turn.put("id", id);
        if (status != null) turn.put("status", status);
        if (started != null) turn.put("startedAt", started);
        turn.put("items", List.of((Object[]) items));
        return turn;
    }

    private static Map<String, Object> user(String text) {
        return Map.of("type", "userMessage", "content", List.of(Map.of("type", "text", "text", text)));
    }

    private static Map<String, Object> agent(String text) {
        return Map.of("type", "agentMessage", "text", text);
    }

    private static Map<String, Object> command(String command, String output) {
        return Map.of("type", "commandExecution", "command", command, "aggregatedOutput", output, "status", "completed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
