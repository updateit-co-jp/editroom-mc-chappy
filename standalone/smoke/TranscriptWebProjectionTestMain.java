package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class TranscriptWebProjectionTestMain {
    private TranscriptWebProjectionTestMain() {
    }

    public static void main(String[] args) throws java.io.IOException {
        verifySplitTableRowColumns();
        List<String> copies = new ArrayList<>();
        List<String> targets = new ArrayList<>();
        String source = "先頭 🚀 `ok`\n"
                + "| 名称 | 内容 | 備考 |\n| --- | --- | --- |\n"
                + "| [場所](./資料/例.java:11) | `a\\|b` | |\n"
                + "| 終端 | テスト |\n"
                + "~~~java title\nclass Example {}\n\n~~~\n"
                + "末尾 ./code/Foo.java:42\n"
                + "~~~\n1\n~~~\n~~~unknown\n2";
        var blocks = TranscriptWebProjection.project(source, true, file -> {
            targets.add(file.target());
            return "link" + targets.size();
        }, value -> {
            copies.add(value);
            return "copy" + copies.size();
        });
        check(blocks.stream().map(row -> row.get("kind")).toList()
                .equals(List.of("text", "table", "code", "text", "code", "code")), "ordered blocks");
        check(blocks.getFirst().get("parts").equals(
                List.of("先頭 🚀 ", Map.of("inline", true, "text", "ok"), "\n")), "inline code");
        check(copies.equals(List.of("名称\t内容\t備考\n場所\ta|b\t\n終端\tテスト\t",
                "class Example {}\n\n", "1\n", "2")), "exact code and TSV, including empty columns");
        check(targets.equals(List.of("./資料/例.java:11", "./code/Foo.java:42")), "link targets");
        check(!blocks.toString().contains("./資料/例.java:11") && blocks.toString().contains("link1"),
                "hidden file target must not cross the bridge");
        check(blocks.get(2).get("info").equals("java title") && blocks.get(2).get("closed").equals(true),
                "fence metadata");
        check(blocks.get(4).get("info").equals("") && blocks.get(5).get("closed").equals(false),
                "missing language and unclosed block");
        check(project("~~~\n~~~\nA|B\n---|---\n1|2").size() == 2, "empty block before a table");
        var largeTable = project("A|B\n---|---\n" + "α|β\n".repeat(260)).getFirst();
        check(largeTable.containsKey("parts") && !largeTable.containsKey("rows"), "large table fallback");
        check(project("").isEmpty(), "empty message");
        verifyContinuedTextIsNotATable();
        var links = project("`./A.java`\n~~~text\n./B.java\n~~~");
        check(links.stream().allMatch(block -> block.get("parts").toString().contains("link=file")),
                "links inside code retained");
        verifyWindows();
        verifyFenceLikeTextAtPageEdges();
        verifyLongTableRowCopy();
        String shell = TranscriptWebProjection.shell();
        check(!shell.contains("@SCRIPT") && !shell.contains("@STYLE") && shell.contains("default-src 'none'")
                && shell.contains("script-src 'sha256-") && shell.contains("style-src 'sha256-")
                && shell.contains("window.codexTranscript"), "offline assets are embedded");
        String gtk = TranscriptWebProjection.shell(true);
        check(shell.contains("connect-src 'none';")
                && gtk.contains("connect-src swt://browserfunction/;")
                && gtk.replace("connect-src swt://browserfunction/;", "connect-src 'none';").equals(shell),
                "Only GTK may connect to SWT's local BrowserFunction handler");
        if (args.length == 1) java.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), shell);
        System.out.println("WEB TRANSCRIPT PROJECTION TESTS PASSED");
    }

    private static void verifyLongTableRowCopy() {
        for (String eol : List.of("\n", "\r\n")) {
            String wide = "日本語".repeat(4_400);
            String header = "A|B" + eol + "---|---" + eol;
            String prefix = "先行する文章" + eol + eol + header;
            for (boolean tableRow : List.of(true, false)) {
                String tail = (tableRow ? "値|" : "") + wide + eol + "次|末尾" + eol;
                var copies = new ArrayList<java.util.function.Supplier<String>>();
                var firstPage = TranscriptWebProjection.project(prefix + tail, true, file -> "file", value -> {
                    copies.add(value);
                    return "copy";
                }, 0, prefix.length());
                check(firstPage.stream().anyMatch(block -> "table".equals(block.get("kind"))) && copies.size() == 1,
                        "the window has a table and one copy action");
                String expected = tableRow ? "A\tB\n値\t" + wide + "\n次\t末尾" : "A\tB";
                check(copies.getFirst().get().equals(expected),
                        "copy checks an overlong row without changing the display cutoff");
            }
        }
    }

    private static void verifyFenceLikeTextAtPageEdges() {
        int cut = 10_240;
        for (String fence : List.of("~~~", "```")) {
            String open = fence + "text\n";
            String body = "a".repeat(cut - open.length()) + fence + "\nkept\n";
            String source = open + body + fence + "\n";
            var copies = new ArrayList<java.util.function.Supplier<String>>();
            var page = TranscriptWebProjection.project(source, true, file -> "file", value -> {
                copies.add(value);
                return "copy";
            }, cut, source.length());
            check(page.size() == 1 && page.getFirst().get("parts").equals(List.of(fence + "\nkept\n")),
                    "middle of a line must not become a closing fence");
            check(copies.size() == 1 && copies.getFirst().get().equals(body), "copy retains the entire block");

            String head = "b".repeat(cut - open.length() - fence.length() - 1) + "\n" + fence;
            String longer = open + head + "notation\nkept\n" + fence + "\n";
            var left = TranscriptWebProjection.project(longer, true, file -> "file", value -> "copy", 0, cut);
            check(left.size() == 1 && left.getFirst().get("parts").equals(List.of(head)),
                    "a clipped line must not turn a literal prefix into a closing fence");
        }
    }

    private static void verifyContinuedTextIsNotATable() {
        final int cut = 10_240;
        for (String eol : List.of("\n", "\r\n")) {
            String continued = "| Label | State |" + eol + "| --- | --- |" + eol + "| EAST | Ready |" + eol + eol;
            String real = "| Real key | Real value |" + eol + "| --- | --- |" + eol + "| West | complete |" + eol;
            for (String start : List.of("> ", "> > ", "- ", "  1. ", "    ")) {
                String left = (start + "Notes on scope and prior releases. ".repeat(400)).substring(0, cut);
                String source = left + continued + real;
                check(project(source).stream().map(block -> block.get("kind")).toList().equals(List.of("text", "table")),
                        "original quote/list/indented line is not a table");
                var copies = new ArrayList<java.util.function.Supplier<String>>();
                var page = TranscriptWebProjection.project(source, true, file -> "file", value -> {
                    copies.add(value);
                    return "copy";
                }, cut, source.length());
                check(page.stream().map(block -> block.get("kind")).toList().equals(List.of("text", "table")),
                        "continued quote/list/indented line must not create an extra table");
                check(page.getFirst().get("parts").equals(List.of(continued))
                        && copies.size() == 1 && copies.getFirst().get().equals("Real key\tReal value\nWest\tcomplete"),
                        "the continued text stays literal and only the real table has a TSV action");
            }

            // Still allow a real table that starts exactly at a source line
            // boundary, and a real header reconstructed from a bounded slice.
            String startsOnLine = "ordinary text" + eol + real;
            check(TranscriptWebProjection.project(startsOnLine, true, file -> "file", value -> "copy",
                    "ordinary text".length() + eol.length(), startsOnLine.length()).getFirst().get("kind").equals("table"),
                    "a new original line can still open a table");
            String heading = "heading".repeat(1_505);
            String longHeader = heading + " | Status" + eol + "--- | ---" + eol + "Key | ready" + eol;
            var copies = new ArrayList<java.util.function.Supplier<String>>();
            var table = TranscriptWebProjection.project(longHeader, true, file -> "file", value -> {
                copies.add(value);
                return "copy";
            }, cut, longHeader.length()).getFirst();
            check(table.get("kind").equals("table") && ((List<?>) table.get("rows")).getFirst()
                    .equals(List.of(List.of(heading), List.of("Status")))
                    && copies.size() == 1 && copies.getFirst().get().equals(heading + "\tStatus\nKey\tready"),
                    "a genuine table retains its original header and TSV when that header spans a page");
        }
    }

    private static void verifyWindows() {
        String source = "~~~java\nfirst\nsecond\n~~~\nA|B\n---|---\n1|2\n3|4\nend\n";
        var copies = new ArrayList<java.util.function.Supplier<String>>();
        int cut = source.indexOf("second");
        int middle = source.indexOf("3|4");
        int[] edges = {0, cut, middle, source.length()};
        for (int i = 0; i < edges.length - 1; i++) {
            var page = TranscriptWebProjection.project(source, true, file -> "file", value -> {
                copies.add(value);
                return "copy";
            }, edges[i], edges[i + 1]);
            check(!page.isEmpty(), "window content");
            if (i == 1) check(Boolean.FALSE.equals(page.getFirst().get("closed")),
                    "the final slice of a long code block is not independently highlighted");
        }
        check(copies.stream().map(java.util.function.Supplier::get).toList().equals(
                List.of("first\nsecond\n", "first\nsecond\n", "A\tB\n1\t2\n3\t4", "A\tB\n1\t2\n3\t4")),
                "whole fenced and tabular text remains available from both pages");

        String longLine = "🚀".repeat(12_000);
        String giant = "~~~text\n" + longLine + "\n~~~\n";
        copies.clear();
        for (int start = 0; start < giant.length(); start += 8192) {
            TranscriptWebProjection.project(giant, true, file -> "file", value -> {
                copies.add(value);
                return "copy";
            }, start, Math.min(start + 8192, giant.length()));
        }
        check(copies.size() == 3 && copies.stream().allMatch(value -> value.get().equals(longLine + "\n")),
                "all slices retain exact code body when a line spans windows");
        copies.clear();
        String delimiter = "~~~\ncode\n~~~\nA|B\n---|---\n1|2";
        TranscriptWebProjection.project(delimiter, true, file -> "file", value -> {
            copies.add(value);
            return "copy";
        }, 0, delimiter.indexOf("---"));
        check(copies.size() == 1 && copies.getFirst().get().equals("code\n"),
                "header before an off-page delimiter must not steal the preceding code action");
    }

    private static void verifySplitTableRowColumns() {
        for (String newline : List.of("\n", "\r\n")) {
            for (boolean outerPipe : List.of(false, true)) {
                for (int column = 1; column <= 2; column++) {
                    String escaped = "\\|TAIL";
                    String value = "p".repeat(10_500) + escaped;
                    var original = new ArrayList<>(List.of("source", "annotation", "ready"));
                    original.set(column, value);
                    String prefix = outerPipe ? "| " : "";
                    String suffix = outerPipe ? " |" : "";
                    String source = prefix + "Source | Detail | Status" + suffix + newline
                            + prefix + "--- | --- | ---" + suffix + newline
                            + prefix + String.join(" | ", original) + suffix + newline
                            + prefix + "following | another | finished" + suffix + newline
                            + "After the table." + newline;
                    String expectedCopies = "Source\tDetail\tStatus\n"
                            + String.join("\t", original).replace(escaped, "|TAIL") + "\nfollowing\tanother\tfinished";
                    // Exercise both the normal paging limit and a boundary
                    // between an escape and its pipe.
                    for (int cut : new int[] {10_240, source.indexOf(escaped) + 1}) {
                        var copies = new ArrayList<java.util.function.Supplier<String>>();
                        for (int[] span : List.of(new int[] {0, cut}, new int[] {cut, source.length()})) {
                            var page = TranscriptWebProjection.project(source, true, file -> "file", valueToCopy -> {
                                copies.add(valueToCopy);
                                return "copy";
                            }, span[0], span[1]);
                            check(page.getFirst().get("kind").equals("table"), "table on both pages");
                            if (span[0] == 0) continue;
                            List<?> rows = (List<?>) page.getFirst().get("rows");
                            List<?> continued = (List<?>) rows.get(1);
                            for (int earlier = 0; earlier < column; earlier++) {
                                check(continued.get(earlier).equals(List.of()), "earlier table cells remain empty");
                            }
                            check(((List<?>) continued.get(column)).getFirst().toString().endsWith("|TAIL"),
                                    "partial cell preserves its column and escaped pipe");
                            if (column == 1) check(continued.get(2).equals(List.of("ready")),
                                    "following status does not shift into the detail column");
                            check(rows.get(2).equals(List.of(List.of("following"), List.of("another"), List.of("finished"))),
                                    "the following complete row stays unchanged");
                        }
                        check(copies.size() == 2 && copies.stream().allMatch(copy -> copy.get().equals(expectedCopies)),
                                "copy always includes the complete original table");
                    }
                }
            }
        }
    }

    private static List<Map<String, Object>> project(String source) {
        return TranscriptWebProjection.project(source, true, file -> "file", text -> "copy");
    }

    private static void check(boolean ok, String test) {
        if (!ok) throw new AssertionError(test);
    }
}
