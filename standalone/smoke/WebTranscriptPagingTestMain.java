package jp.updateit.editroom.mcchappy.ui;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.Clipboard;

import jp.updateit.editroom.mcchappy.core.MiniJson;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;

/** Exercises the production byte budget, callbacks and reuse markers, not a mock projection. */
public final class WebTranscriptPagingTestMain {
    private WebTranscriptPagingTestMain() { }

    public static void main(String[] args) {
        testRowByteSize();
        try (var renderer = new ChatTranscriptRenderer(new StyledText(), null, null)) {
            var paging = new WebTranscriptPaging(renderer, () -> { });
            var callbacks = new HashMap<String, Runnable>();
            String source = "あ".repeat(10_239) + "😀" + "語".repeat(10_238) + "\r\n" + "終端";
            renderer.appendAssistant(source);
            StringBuilder rebuilt = new StringBuilder();
            for (int i = 0; i < 5; i++) {
                var row = row(paging, callbacks);
                String body = body(row);
                check(!Character.isHighSurrogate(body.charAt(body.length() - 1)) && !body.endsWith("\r"),
                        "must not split UTF-16 pairs or CRLF");
                rebuilt.append(body);
                action(row, callbacks, "view.transcript.copyMessage").run();
                check(source.equals(Clipboard.last), "message copy must keep the entire original");
                Runnable next = action(row, callbacks, "view.web.laterPart");
                if (next == null) break;
                next.run();
            }
            check(source.contentEquals(rebuilt), "all original UTF-16 text must be reachable");
            paging.invalidate();
            action(row(paging, callbacks), callbacks, "view.web.earlierPart").run();
            check(body(row(paging, callbacks)).contains("語"), "previous slice");
            paging.shrink();
            var smaller = row(paging, callbacks);
            check(body(smaller).length() <= 2560 && !smaller.containsKey("reuse"), "smaller independent replay");
            paging.reset();
            renderer.clear();

            // Each chunk copies the whole table/code block, never just the rendered slice.
            String code = "int x = 123;\n".repeat(900);
            renderer.appendAssistant("~~~java\n" + code + "~~~");
            var first = row(paging, callbacks);
            action(first, callbacks, "view.web.laterPart").run();
            var second = row(paging, callbacks);
            Map<?, ?> block = firstBlock(second);
            check("code".equals(block.get("kind")), "second chunk must retain the code fence");
            callbacks.get(block.get("copy")).run();
            check(code.equals(Clipboard.last), "second chunk must copy all code");
            paging.reset();
            renderer.clear();

            String cells = "|大阪|1234567890123456789012345678901234567890|\n".repeat(260);
            renderer.appendAssistant("|都市|数値|\n|---|---|\n" + cells);
            first = row(paging, callbacks);
            action(first, callbacks, "view.web.laterPart").run();
            second = row(paging, callbacks);
            block = firstBlock(second);
            check("table".equals(block.get("kind")), "second chunk must repeat the table header");
            callbacks.get(block.get("copy")).run();
            check(("都市\t数値\n" + "大阪\t1234567890123456789012345678901234567890\n".repeat(260).stripTrailing())
                    .equals(Clipboard.last), "full table TSV");
            paging.reset();
            renderer.clear();

            // Only a complete message with exactly one code block drops its duplicate button.
            for (var entry : Map.of("```\nmake\n```", true, "\n```java\nint a;\n```\n\n", true,
                    "Run:\n```\nmake\n```", false, "```\na\n```\n```\nb\n```", false,
                    "plain", false, "|a|b|\n|---|---|\n|1|2|", false,
                    "~~~java\n" + code + "~~~", false).entrySet()) {
                renderer.appendAssistant(entry.getKey());
                var only = row(paging, callbacks);
                check(entry.getValue() == only.containsKey("copyInBlock"), "sole code block: " + entry.getKey());
                action(only, callbacks, "view.transcript.copyMessage").run();
                check(renderer.copyableMessageTexts().equals(List.of(Clipboard.last)), "the menu can still copy the original message");
                if (entry.getValue()) check(callbacks.get(firstCode(only).get("copy"))
                        instanceof TranscriptDisplay.CopyAction copy && copy.copy(), "code copy reports its result");
                paging.reset();
                renderer.clear();
            }

            String escaped = "\u0001".repeat(12500) + "end";
            renderer.appendAssistant("a" + escaped);
            first = row(paging, callbacks);
            check(body(first).length() < 10_240 && action(first, callbacks, "view.web.laterPart") != null,
                    "JSON byte cost must shrink a slice without hiding its continuation");
            paging.reset();
            renderer.clear();

            testUnifiedFiles(renderer, paging, callbacks);

            // The same finalized rows must be reused throughout a live stream.
            renderer.setConversationOnly(true);
            for (int i = 0; i < 20; i++) renderer.appendAssistant("answer " + i);
            renderer.beginStreaming(Role.ASSISTANT, "Codex");
            row(paging, callbacks);
            int reused = 0;
            for (int i = 0; i < 50; i++) {
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "x");
                Map<String, Object> packet = new HashMap<>();
                callbacks.clear();
                paging.project(packet, callbacks);
                for (Object entry : (List<?>) packet.get("rows")) {
                    if (((Map<?, ?>) entry).containsKey("reuse")) ++reused;
                }
            }
            check(reused == 1000, "expected all 20 finalized messages, never the changing tail: " + reused);
            System.out.println("FINALIZED ROW CACHE HITS: " + reused + "/1000; 50 streaming updates");
            paging.reset();
            testFileReferenceEdges();
            testActions(paging, callbacks);
            testHistory(renderer, paging, callbacks);
            testExcludedRow(renderer, paging, callbacks);
        }
        System.out.println("WEB TRANSCRIPT CONTINUATION, COPY, ACTION AND CACHE TESTS PASSED");
    }

    private static void testExcludedRow(ChatTranscriptRenderer renderer, WebTranscriptPaging paging,
            Map<String, Runnable> callbacks) {
        renderer.clear();
        paging.reset();
        renderer.setConversationOnly(true);
        String hidden = "テスト結果と `int value` の表示を確認します。\n".repeat(315).strip();
        renderer.appendAssistant(hidden);
        renderer.appendAssistant("表示中".repeat(3300));
        renderer.beginStreaming(Role.ASSISTANT, "Codex");
        var earlier = rowIncludingNavigation(paging, callbacks);
        check("earlier".equals(earlier.get("id")), "previous answer must be outside the byte budget");
        long last = lastId(callbacks);
        for (int i = 0; i < 20; i++) {
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "x");
            earlier = rowIncludingNavigation(paging, callbacks);
            // Only two live copy callbacks and the navigation link should
            // allocate new IDs. Re-projecting the hidden answer creates two more.
            long next = lastId(callbacks);
            check(next - last == 3, "offscreen Markdown projected during live updates: " + (next - last));
            last = next;
        }
        // A smaller replacement with the same block ID must become visible.
        var page = renderer.displayPage(0, 32);
        var rows = new ArrayList<>(page.rows());
        var first = rows.getFirst();
        rows.set(0, new TranscriptDisplay.Row(first.id(), first.role(), first.label(),
                "replacement", true, true, first.actions()));
        var packet = new HashMap<String, Object>();
        callbacks.clear();
        paging.project(new TranscriptDisplay(page.epoch(), 0, 3, rows), packet, callbacks);
        check("replacement".equals(body((Map<?, ?>) ((List<?>) packet.get("rows")).getFirst())),
                "do not skip a replacement with the same row ID");
        earlier = rowIncludingNavigation(paging, callbacks);
        action(earlier, callbacks, "view.web.earlier").run();
        var previous = row(paging, callbacks);
        check(previous.containsKey("blocks") && !previous.containsKey("reuse"), "first visit needs full content");
        action(previous, callbacks, "view.transcript.copyMessage").run();
        check(hidden.equals(Clipboard.last), "previous answer still copies the complete original");
        paging.reset();
    }

    private static long lastId(Map<String, Runnable> callbacks) {
        return callbacks.keySet().stream().mapToLong(id -> Long.parseLong(id.substring(1))).max().orElseThrow();
    }

    private static Map<?, ?> rowIncludingNavigation(WebTranscriptPaging paging, Map<String, Runnable> callbacks) {
        var packet = new HashMap<String, Object>();
        callbacks.clear();
        paging.project(packet, callbacks);
        var rows = (List<?>) packet.get("rows");
        check(rows.size() == 3, "earlier + previous answer + stream");
        return (Map<?, ?>) rows.getFirst();
    }

    private static void testHistory(ChatTranscriptRenderer renderer, WebTranscriptPaging paging,
            Map<String, Runnable> callbacks) {
        for (int size : new int[] { 1, 900 }) {
            renderer.clear();
            paging.reset();
            var ids = new ArrayList<Long>();
            for (int i = 0; i < 70; i++) {
                ids.add(renderer.appendHistoryItem(Role.COMMAND, "tool", i + ": " + "あ".repeat(size), null));
            }
            paging.focusItem(0, ids.getFirst());
            int next = 0;
            for (int step = 0; step < ids.size(); step++) {
                var packet = new HashMap<String, Object>();
                callbacks.clear();
                paging.project(packet, callbacks);
                check(MiniJson.stringify(packet).getBytes(StandardCharsets.UTF_8).length < 60 * 1024, "history budget");
                Runnable later = null;
                for (Object value : (List<?>) packet.get("rows")) {
                    var row = (Map<?, ?>) value;
                    if ("later".equals(row.get("id"))) later = action(row, callbacks, "view.web.later");
                    else if (!"earlier".equals(row.get("id"))) {
                        check(ids.get(next).toString().equals(row.get("id")), "skipped history row " + next);
                        next++;
                    }
                }
                if (later == null) break;
                later.run();
            }
            check(next == ids.size(), "all archive rows must be reachable in order");

            paging.reset();
            paging.focusItem(35, ids.get(35));
            var packet = new HashMap<String, Object>();
            paging.project(packet, callbacks);
            check(ids.get(35).toString().equals(packet.get("focusRow")), "pin the chosen item");
            // The first packet did not paint. A smaller replay must keep
            // the selection and focus even though fewer rows will fit.
            paging.shrink();
            packet.clear();
            paging.project(packet, callbacks);
            check(ids.get(35).toString().equals(packet.get("focusRow")), "replay must focus the chosen item");
            paging.acknowledgeFocus();
            packet.clear();
            paging.project(packet, callbacks);
            check(!packet.containsKey("focusRow"), "later paints must not steal focus after the ACK");
            var earlier = (Map<?, ?>) ((List<?>) packet.get("rows")).getFirst();
            action(earlier, callbacks, "view.web.earlier").run();
            packet.clear();
            paging.project(packet, callbacks);
            var rows = (List<?>) packet.get("rows");
            check(ids.get(34).toString().equals(((Map<?, ?>) rows.get(rows.size() - 2)).get("id")),
                    "previous page ends just before the selected item");
            action((Map<?, ?>) rows.getLast(), callbacks, "view.web.later").run();
            // A delayed ACK for "earlier" cannot consume the new "later" move.
            paging.acknowledgeFocus();
            packet.clear();
            paging.project(packet, callbacks);
            check(ids.get(35).toString().equals(packet.get("focusRow")), "older ACK must not consume a newer move");
            check(ids.get(35).toString().equals(row(paging, callbacks).get("id")), "return to selected item");
        }
    }

    private static void testFileReferenceEdges() {
        var opened = new ArrayList<String>();
        try (var renderer = new ChatTranscriptRenderer(new StyledText(), null, null,
                link -> opened.add(link.target()))) {
            var paging = new WebTranscriptPaging(renderer, () -> { });
            var callbacks = new HashMap<String, Runnable>();
            String other = "./docs/Guide.java:12";
            for (String fence : List.of("", "~~~java\n")) {
                for (String path : List.of("src/main/demo/Widget.java:42", "./src/main/demo/Widget.java:42:18",
                        "C:\\work\\demo\\Widget.java:42", "./src/main/demo/Widget.java#L42C18")) {
                    for (int split : new int[] {8, path.indexOf(".java") + 2, path.length() - 1}) {
                        String content = "x".repeat(10_240 - fence.length() - split - 1)
                                + " " + path + " after\nReference " + other + "\r\n";
                        String source = fence + content + (fence.isEmpty() ? "" : "~~~\n");
                        renderer.clear();
                        paging.reset();
                        renderer.appendAssistant(source);
                        var first = row(paging, callbacks);
                        opened.clear();
                        openProjectedLinks(first, callbacks);
                        check(opened.isEmpty(), "the first window must not link a partial reference " + opened);
                        action(first, callbacks, "view.web.laterPart").run();
                        for (int pass = 0; pass < 2; pass++) {
                            var second = row(paging, callbacks);
                            opened.clear();
                            openProjectedLinks(second, callbacks);
                            check(opened.equals(List.of(path, other)), "links after paging must use full targets: " + opened);
                            if (!fence.isEmpty()) {
                                callbacks.get(firstBlock(second).get("copy")).run();
                                check(content.equals(Clipboard.last), "code copy across shifted edge still returns the entire code");
                            }
                            action(second, callbacks, "view.web.earlierPart").run();
                            var earlier = row(paging, callbacks);
                            opened.clear();
                            openProjectedLinks(earlier, callbacks);
                            check(opened.isEmpty(), "returning must not recreate a clipped link");
                            if (pass == 0) action(earlier, callbacks, "view.web.laterPart").run();
                        }
                    }
                }
            }
            String path = "./src/main/demo/Widget.java:42";
            String line = "before " + path + " after";
            check(ConversationMarkdown.fileReferenceEdge(line, 12, false) == 7 + path.length(),
                    "an earlier-window edge advances past a whole file reference");
            check(ConversationMarkdown.fileReferenceEdge(line, 12, true) == 7
                            && ConversationMarkdown.fileReferenceEdge(line, 7, true) == 7,
                    "forward moves surround the reference without pulling in neighboring tokens");
            String surrounded = " ./demo/" + "x".repeat(1500) + ".java ";
            check(ConversationMarkdown.fileReferenceEdge(surrounded, 750, true) == 750,
                    "an overlong token does not move a continuation edge");
        }
    }

    private static void openProjectedLinks(Object value, Map<String, Runnable> callbacks) {
        if (value instanceof Map<?, ?> node) {
            if (node.get("link") instanceof String id) callbacks.get(id).run();
            else for (Object child : node.values()) openProjectedLinks(child, callbacks);
        } else if (value instanceof List<?> children) {
            for (Object child : children) openProjectedLinks(child, callbacks);
        }
    }

    private static void testActions(WebTranscriptPaging paging, Map<String, Runnable> callbacks) {
        var actions = new ArrayList<TranscriptDisplay.Action>();
        var visited = new ArrayList<Integer>();
        for (int i = 0; i < 125; i++) {
            int id = i;
            actions.add(new TranscriptDisplay.Action("file-" + id, "path-" + id, () -> visited.add(id)));
        }
        var row = new TranscriptDisplay.Row(9, "changes", "files", "", false, false, actions);
        var page = new TranscriptDisplay(1, 0, 1, List.of(row));
        for (int i = 0; i < 10; i++) {
            var packet = new HashMap<String, Object>();
            callbacks.clear();
            paging.project(page, packet, callbacks);
            var output = (Map<?, ?>) ((List<?>) packet.get("rows")).getFirst();
            for (Object item : (List<?>) output.get("actions")) {
                var button = (Map<?, ?>) item;
                if (button.get("label").toString().startsWith("file-")) callbacks.get(button.get("id")).run();
            }
            var next = action(output, callbacks, "view.web.moreActions");
            if (next == null) break;
            next.run();
        }
        check(visited.size() == 125, "all actions must remain reachable");
        for (int i = 0; i < 125; i++) check(visited.get(i) == i, "retained action order and original identity");
    }

    private static Map<?, ?> row(WebTranscriptPaging paging, Map<String, Runnable> callbacks) {
        var packet = new HashMap<String, Object>();
        callbacks.clear();
        paging.project(packet, callbacks);
        check(MiniJson.stringify(packet).getBytes(StandardCharsets.UTF_8).length < 60 * 1024, "bounded packet");
        for (Object entry : (List<?>) packet.get("rows")) {
            var row = (Map<?, ?>) entry;
            if (!"history".equals(row.get("role"))) return row;
        }
        throw new AssertionError("missing transcript row");
    }

    private static void testRowByteSize() {
        String decoration = "日本語😀\r\n| \"チェック\"\tC:\\作業\\File.java|";
        var actions = List.of(Map.of("id", "a1", "label", "表示", "title", decoration));
        for (int length : new int[] { 0, 511, 512, 513, 10_240 }) {
            assertExactBytes(Map.of("text", "a".repeat(length), "label", decoration, "actions", actions));
        }

        // Every UTF-16 code unit independently, including escaped controls and
        // isolated surrogates. Prefix each batch so the optimized path runs.
        var text = new StringBuilder("a".repeat(512));
        for (int code = 0; code <= Character.MAX_VALUE; code++) {
            text.append((char) code).append('|');
            if ((code & 0xff) == 0xff) {
                assertExactBytes(Map.of("text", text.toString(), "actions", actions));
                text.setLength(512);
            }
        }
        text.append(Character.toChars(Character.MIN_SUPPLEMENTARY_CODE_POINT));
        text.append(Character.toChars(Character.MAX_CODE_POINT));
        text.append(decoration);
        assertExactBytes(Map.of("text", text.toString(), "actions", actions));

        // Check byte lengths on both sides of the per-page and transport budgets,
        // not just char counts or ASCII. The delimiter is counted as before.
        for (int limit : new int[] { 54 * 1024, 64 * 1024 }) {
            for (int difference = -1; difference <= 1; difference++) {
                var row = new java.util.LinkedHashMap<String, Object>();
                row.put("text", decoration);
                row.put("actions", actions);
                if (limit == 64 * 1024) row.put("metadata", "x".repeat(5_000));
                int padding = limit + difference - serializedBytes(row);
                row.put("text", decoration + Character.toString(27).repeat(padding / 6) + "x".repeat(padding % 6));
                check(WebTranscriptPaging.rowBytes(row) == limit + difference,
                        "byte-limit edge: " + limit + " " + difference);
            }
        }
    }

    private static void assertExactBytes(Map<String, Object> row) {
        check(WebTranscriptPaging.rowBytes(row) == serializedBytes(row),
                "body size must match the unchanged JSON sender");
    }

    private static int serializedBytes(Map<String, Object> row) {
        return MiniJson.stringify(row).getBytes(StandardCharsets.UTF_8).length + 1;
    }

    private static Map<?, ?> firstCode(Map<?, ?> row) {
        return ((List<?>) row.get("blocks")).stream().map(block -> (Map<?, ?>) block)
                .filter(block -> "code".equals(block.get("kind"))).findFirst().orElseThrow();
    }

    private static Map<?, ?> firstBlock(Map<?, ?> row) {
        return (Map<?, ?>) ((List<?>) row.get("blocks")).getFirst();
    }

    private static String body(Map<?, ?> row) {
        return (String) ((List<?>) firstBlock(row).get("parts")).getFirst();
    }

    private static Runnable action(Map<?, ?> row, Map<String, Runnable> callbacks, String key) {
        for (Object item : (List<?>) row.get("actions")) {
            var button = (Map<?, ?>) item;
            if (UiMessages.text(key).equals(button.get("label"))) return callbacks.get(button.get("id"));
        }
        return null;
    }

    private static void testUnifiedFiles(ChatTranscriptRenderer renderer, WebTranscriptPaging paging,
            Map<String, Runnable> callbacks) {
        var cwd = java.nio.file.Path.of("/fixture").toAbsolutePath().resolve("deep/".repeat(60));
        String answer = "日本語\n## Changed Files (1)\n- `src/Result.java`\n\n" + "z".repeat(3100);
        var reviewed = new ArrayList<String>();
        renderer.setChangedFileActions((turn, files) -> List.of(new ChatTranscriptRenderer.ChangedFileAction(
                "M", "src/Result.java", "Compare", () -> reviewed.add(turn), () -> reviewed.add("reveal"),
                cwd.resolve("src/Result.java"), cwd)), null);
        renderer.appendAssistant(answer);
        renderer.appendFileChanges("own-turn", new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID,
                List.of(new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("src/Result.java", "update"))));
        var output = row(paging, callbacks);
        var blocks = (List<?>) output.get("blocks");
        var block = blocks.stream().map(value -> (Map<?, ?>) value)
                .filter(value -> "files".equals(value.get("kind"))).findFirst().orElseThrow();
        var rows = (List<?>) block.get("rows");
        var file = (Map<?, ?>) rows.getFirst();
        check(rows.size() == 1 && "text".equals(block.get("info")) && "M".equals(file.get("status"))
                && "Result.java".equals(file.get("path")), "one status and path in the text-style change block");
        callbacks.get(((Map<?, ?>) file.get("diff")).get("id")).run();
        callbacks.get(((Map<?, ?>) file.get("reveal")).get("id")).run();
        check(reviewed.equals(List.of("own-turn", "reveal")), "only Java-owned inline actions");
        check(callbacks.get(block.get("copy")) instanceof TranscriptDisplay.CopyAction copy && copy.copy()
                && "M src/Result.java".equals(Clipboard.last), "copy code excludes all action labels");
        action(output, callbacks, "view.transcript.copyMessage").run();
        check(answer.equals(Clipboard.last), "unmodified answer copied from a merged list");
        renderer.setChangedFilePath("ABSOLUTE");
        var fullBlocks = (List<?>) row(paging, callbacks).get("blocks");
        var fullBlock = fullBlocks.stream().map(value -> (Map<?, ?>) value)
                .filter(value -> "files".equals(value.get("kind"))).findFirst().orElseThrow();
        var fullFile = (Map<?, ?>) ((List<?>) fullBlock.get("rows")).getFirst();
        check(cwd.resolve("src/Result.java").toString().equals(fullFile.get("path")),
                "an absolute path longer than 256 characters is not shortened when the page has room");
        check(callbacks.get(fullBlock.get("copy")) instanceof TranscriptDisplay.CopyAction original && original.copy()
                && "M src/Result.java".equals(Clipboard.last), "the selected mode does not change file-list copy");
        renderer.setChangedFilePath("DUPLICATES");
        paging.shrink();
        output = row(paging, callbacks);
        boolean found = false;
        for (Object entry : (List<?>) output.get("actions")) {
            var button = (Map<?,?>) entry;
            if ("Result.java [view.changes.diff]".equals(button.get("label"))) {
                callbacks.get(button.get("id")).run();
                found = true;
            }
        }
        check(found && reviewed.getLast().equals("own-turn"), "bounded slice keeps a named compare action");
        renderer.setChangedFileActions(null, null);
        renderer.clear();
        paging.reset();
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
