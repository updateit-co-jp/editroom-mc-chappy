package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class ThreadDetailsTestMain {
    private ThreadDetailsTestMain() { }

    public static void main(String[] args) throws Exception {
        verifyPageCountDoesNotWaitForArchiveIO();
        try (CodexAppServerClient client = CodexAppServerClient.launch(
                List.of("python3", args[0]), Path.of("."), new JsonRpcListener() { },
                Duration.ofSeconds(5), Duration.ofSeconds(5), Map.of())) {
            client.initialize("history_test", "History test", "0.14.1").get(5, TimeUnit.SECONDS);
            ThreadDetailsPage first = client.readThreadDetailsPage("details", null).get(5, TimeUnit.SECONDS);
            require(first.turns().size() == 2 && first.nextCursor() != null, "first full page missing");
            require(first.text().contains("START0" + "x".repeat(25000) + "END0"), "history text was truncated");
            require(first.text().contains("UNABRIDGED_DIFF"), "full diff must not be summarized away");
            ThreadDetailsPage last = client.readThreadDetailsPage("details", first.nextCursor(), first.itemPages())
                    .get(5, TimeUnit.SECONDS);
            require(last.turns().size() == 1 && last.nextCursor() == null && last.text().contains("END2"),
                    "must read all pages using the opaque cursor");
            for (String id : List.of("items-only", "empty-turns")) {
                ThreadDetailsPage items = client.readThreadDetailsPage(id, null).get(5, TimeUnit.SECONDS);
                require(items.itemPages() && items.text().contains("item-part-0"), "items fallback missing: " + id);
                ThreadDetailsPage next = client.readThreadDetailsPage(id, items.nextCursor(), items.itemPages())
                        .get(5, TimeUnit.SECONDS);
                require(next.itemPages() && next.nextCursor() == null && next.text().contains("item-part-1"),
                        "item continuation must not restart from turns/list");
            }
            require(client.readThreadDetailsPage("legacy", null).get(5, TimeUnit.SECONDS).text().contains("END0"),
                    "unsupported read-only pagination must support legacy thread/read");
            for (String id : List.of("summaries", "missing-data")) {
                expectFailure(() -> client.readThreadDetailsPage(id, null).get(5, TimeUnit.SECONDS));
            }
            ThreadDetailsPage partial = client.readThreadDetailsPage("partial", null).get(5, TimeUnit.SECONDS);
            expectFailure(() -> client.readThreadDetailsPage("partial", partial.nextCursor()).get(5, TimeUnit.SECONDS));
        }
        var exact = new ThreadDetailsPage(List.of(Map.of("id", "white", "items", List.of(
                Map.of("type", "agentMessage", "text", "    indented\n\n")))), null);
        require(exact.text().contains("    indented\n\n"), "Full history must retain indentation and newlines");
        String unicode = "x".repeat(ThreadDetailsArchive.PAGE_CHARS - 1) + "\uD83D\uDE80" + "tail".repeat(20000);
        ThreadDetailsArchive archive = new ThreadDetailsArchive();
        var directoryField = ThreadDetailsArchive.class.getDeclaredField("directory");
        directoryField.setAccessible(true);
        Path directory = (Path) directoryField.get(archive);
        archive.append(unicode);
        archive.append("\nNEXT API PAGE\n");
        StringBuilder rebuilt = new StringBuilder();
        for (int i = 0; i < archive.pageCount(); i++) {
            String page = archive.read(i);
            require(page.length() <= ThreadDetailsArchive.PAGE_CHARS, "UI page must stay bounded");
            rebuilt.append(page);
        }
        require(rebuilt.toString().equals(unicode + "\nNEXT API PAGE\n"), "disk paging lost text or Unicode");
        archive.close();
        archive.close();
        require(archive.pageCount() == 0, "closed archive count");
        require(!Files.exists(directory), "closing details must delete its temporary archive");
        expectFailure(() -> archive.append("closed"));
        System.out.println("FULL HISTORY PAGINATION, READ-ONLY FALLBACK, FAILURE AND DISK PAGE TESTS PASSED");
    }

    private static void verifyPageCountDoesNotWaitForArchiveIO() throws Exception {
        try (var archive = new ThreadDetailsArchive(); var worker = Executors.newSingleThreadExecutor()) {
            archive.append("already published");
            // append/read/close hold this same monitor across I/O; park it
            // without relying on a particular disk speed or native widget.
            synchronized (archive) {
                try {
                    require(worker.submit(archive::pageCount).get(2, TimeUnit.SECONDS) == 1,
                            "only completed pages should be visible");
                } catch (TimeoutException error) {
                    throw new AssertionError("UI page count waited for the archive I/O monitor", error);
                }
            }
            archive.append("a".repeat(ThreadDetailsArchive.PAGE_CHARS + 1));
            require(archive.pageCount() == 3 && "a".equals(archive.read(2)),
                    "count should include all newly written pages");
        }
    }

    private interface Action { void run() throws Exception; }
    private static void expectFailure(Action action) throws Exception {
        try { action.run(); } catch (Exception expected) { return; }
        throw new AssertionError("Operation must fail instead of returning partial history as complete");
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
