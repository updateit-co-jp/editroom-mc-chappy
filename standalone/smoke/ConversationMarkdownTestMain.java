package jp.updateit.editroom.mcchappy.ui;

public final class ConversationMarkdownTestMain {
    private ConversationMarkdownTestMain() {
    }

    public static void main(String[] args) {
        String input = "Explanation\n```json\n{\"ok\":true}\n```\nDone";
        ConversationMarkdown.Rendered rendered = ConversationMarkdown.render(input);
        require(!rendered.text().contains("```"), "fence markers must not be rendered");
        require(rendered.text().contains("json\n{\"ok\":true}"), "language and code must be retained");
        require(rendered.codeRanges().size() == 1, "one code range expected");
        ConversationMarkdown.CodeRange range = rendered.codeRanges().get(0);
        require(range.length() > 0, "code range must have content");
        require(range.block(), "fenced code must be marked as a block");
        String code = rendered.text().substring(range.start(), range.start() + range.length());
        require(code.contains("{\"ok\":true}"), "code range must cover JSON");

        ConversationMarkdown.Rendered inline = ConversationMarkdown.render("Use `model/list` here");
        require(!inline.text().contains("`"), "inline code delimiters must not be rendered");
        require(inline.codeRanges().size() == 1, "one inline code range expected");
        ConversationMarkdown.CodeRange inlineRange = inline.codeRanges().get(0);
        require(!inlineRange.block(), "inline code must not be marked as a block");
        require("model/list".equals(inline.text().substring(
                inlineRange.start(), inlineRange.start() + inlineRange.length())),
                "inline code range must cover the code span");

        ConversationMarkdown.Rendered openFence = ConversationMarkdown.render("```java\nclass A {}");
        require(openFence.codeRanges().size() == 1, "open fence must style through end of message");
        ConversationMarkdown.Rendered blankLineBlock = ConversationMarkdown.render(
                "```text\nfirst\n\nthird\n```");
        ConversationMarkdown.CodeRange blankLineRange = blankLineBlock.codeRanges().get(0);
        require(blankLineRange.block(), "blank-line fenced code must remain a block");
        String blankLineCode = blankLineBlock.text().substring(
                blankLineRange.start(), blankLineRange.start() + blankLineRange.length());
        require(blankLineCode.contains("first\n\nthird"),
                "block range must include blank code lines so their background can be painted");

        ConversationMarkdown.Rendered literalBackticks = ConversationMarkdown.render(
                "```java\nString value = `literal`;\n```");
        require(literalBackticks.text().contains("`literal`"),
                "backticks inside fenced code must be preserved literally");
        require(literalBackticks.codeRanges().size() == 1,
                "fenced code must remain one contiguous background range");

        ConversationMarkdown.Rendered windowsLink = ConversationMarkdown.render(
                "[src/jp/example/PdfExportOperation.java:126]"
                        + "(C:/work/ws/project/src/jp/example/PdfExportOperation.java:126)");
        require("src/jp/example/PdfExportOperation.java:126".equals(windowsLink.text()),
                "file Markdown links must render only their label");
        require(windowsLink.fileLinks().size() == 1,
                "Windows Markdown file link must be projected");
        ConversationMarkdown.FileLink projectedWindows = windowsLink.fileLinks().get(0);
        require("C:/work/ws/project/src/jp/example/PdfExportOperation.java:126"
                .equals(projectedWindows.target()),
                "Windows Markdown link target must be retained");
        require(projectedWindows.length() == windowsLink.text().length(),
                "file link range must cover the visible label");

        ConversationMarkdown.Rendered macReference = ConversationMarkdown.render(
                "Declared at /Users/me/ws/project/src/example/Export.java:42:7");
        require(macReference.fileLinks().size() == 1,
                "macOS absolute file reference must be detected");
        require("/Users/me/ws/project/src/example/Export.java:42:7"
                .equals(macReference.fileLinks().get(0).target()),
                "macOS file reference target must include line and column");

        for (String target : java.util.List.of("/workspace/Example.java:42", "C:\\src\\資料.java:3",
                "./docs/設計（案）.txt#L5C7", "../src/Example.java:4:3")) {
            String line = "参照（" + target + "）です。";
            var renderedLine = ConversationMarkdown.render(line);
            require(renderedLine.text().equals(line) && renderedLine.fileLinks().size() == 1,
                    "Fullwidth punctuation must stay visible: " + line);
            var link = renderedLine.fileLinks().getFirst();
            require(link.target().equals(target) && link.start() == 3 && link.length() == target.length(),
                    "Do not include the fullwidth closing parenthesis or trailing prose: " + link);
        }
        var adjacent = ConversationMarkdown.render("（/a.txt:1）と（/b.txt:2）");
        require(adjacent.fileLinks().stream().map(ConversationMarkdown.FileLink::target).toList()
                        .equals(java.util.List.of("/a.txt:1", "/b.txt:2")),
                "Adjacent fullwidth references must remain independent");
        var namedFile = ConversationMarkdown.render("/workspace/設計（案）.txt");
        require(namedFile.fileLinks().getFirst().target().equals("/workspace/設計（案）.txt"),
                "A filename may contain fullwidth punctuation");

        ConversationMarkdown.Rendered relativeReference = ConversationMarkdown.render(
                "See `src/example/Export.java:9` for details");
        require(relativeReference.fileLinks().size() == 1,
                "inline-code relative file reference must be detected");
        require(relativeReference.codeRanges().size() == 1,
                "file references inside inline code must retain code styling");

        ConversationMarkdown.Rendered windowsBackslash = ConversationMarkdown.render(
                "Declared at C:\\work\\ws\\project\\src\\Export.java:18");
        require(windowsBackslash.fileLinks().size() == 1,
                "Windows backslash file reference must be detected");
        require("C:\\work\\ws\\project\\src\\Export.java:18"
                .equals(windowsBackslash.fileLinks().get(0).target()),
                "Windows backslash target must be retained verbatim");

        ConversationMarkdown.Rendered fragmentReference = ConversationMarkdown.render(
                "See src/example/Export.java#L42C7");
        require(fragmentReference.fileLinks().size() == 1,
                "line-fragment file reference must be detected");

        ConversationMarkdown.Rendered assistantPath = ConversationMarkdown.render(
                "Changed `hive/src/main/java/jp/updateit/hive/controller/api/post/sharepublic/"
                        + "RegisterpasswordController.java:42` successfully.");
        require(assistantPath.fileLinks().size() == 1,
                "An assistant's project-relative Java source path must be a clickable file reference");

        ConversationMarkdown.Rendered webLink = ConversationMarkdown.render(
                "[OpenAI](https://openai.com/docs)");
        require(webLink.fileLinks().isEmpty(), "web URLs must not be treated as Eclipse files");
        require(webLink.text().contains("[OpenAI](https://openai.com/docs)"),
                "unsupported web Markdown links must remain visible verbatim");
        ConversationMarkdown.Rendered rawWebUrl = ConversationMarkdown.render(
                "See https://openai.com/docs for documentation");
        require(rawWebUrl.fileLinks().isEmpty(),
                "raw web URLs must not be treated as Eclipse files");

        verifyInlineCode("Use ``a`b`` here", "Use a`b here", "a`b");
        verifyInlineCode("Use ``` ``value`` ``` here", "Use ``value`` here", "``value``");
        verifyInlineCode("Use ``unclosed and `value`", "Use ``unclosed and value", "value");
        verifyInlineCode("Use ``   `` here", "Use " + "   " + " here", "   ");
        require(ConversationMarkdown.render("Keep `` as text").codeRanges().isEmpty(),
                "An unmatched delimiter must remain literal");
        verifyParenthesizedFileReferences();
        verifyOrderedFileReferences();
        verifyTables();
        System.out.println("CONVERSATION MARKDOWN TEST PASSED");
    }

    private static void verifyOrderedFileReferences() {
        String message = "説明 😀 [設定](file:README) [対象外](README:12) [参照](https://example.org/doc)\n"
                + "src/File.java:42:3 `C:\\src\\Defs.java#L42C7`\n"
                + "| 列名 | 値 |\n| --- | --- |\n| 画像 | [場所](./image.png) |\n\n"
                + "~~~\n/workspace/README.md\n~~~";
        var rendered = ConversationMarkdown.render(message, true);
        var expected = java.util.List.of("file:README", "src/File.java:42:3", "C:\\src\\Defs.java#L42C7",
                "./image.png", "/workspace/README.md");
        require(rendered.fileLinks().stream().map(ConversationMarkdown.FileLink::target).toList().equals(expected),
                "Only file references, in document order: " + rendered.fileLinks());
        int offset = 0;
        for (var link : rendered.fileLinks()) {
            int end = link.start() + link.length();
            require(link.start() >= offset && rendered.text().substring(link.start(), end).equals(link.label()),
                    "Disjoint UTF-16 link ranges must match their labels");
            offset = end;
        }
    }

    private static void verifyInlineCode(String source, String text, String code) {
        var rendered = ConversationMarkdown.render(source);
        require(rendered.text().equals(text), "Inline code text mismatch: " + rendered.text());
        require(rendered.codeRanges().size() == 1, "Inline code needs a single span");
        var range = rendered.codeRanges().getFirst();
        require(!range.block() && rendered.text().substring(range.start(),
                range.start() + range.length()).equals(code),
                "Inline style range must cover exactly the code contents");
    }

    private static void verifyParenthesizedFileReferences() {
        verifyRawFileReference("See (/workspace/src/Example.java:42), then return.",
                "/workspace/src/Example.java:42");
        verifyRawFileReference("See ((C:/workspace/notes(v2).txt#L42C7)).",
                "C:/workspace/notes(v2).txt#L42C7");
        verifyRawFileReference("See (./src/日本語(案).java:8:2) in the project.",
                "./src/日本語(案).java:8:2");
        verifyRawFileReference("Read (src)/notes(2).txt when ready.", "(src)/notes(2).txt");
        verifyRawFileReference("Review /workspace/archive(2026)/notes.txt:12.",
                "/workspace/archive(2026)/notes.txt:12");
    }

    private static void verifyRawFileReference(String source, String target) {
        var rendered = ConversationMarkdown.render(source);
        require(rendered.text().equals(source), "Prose punctuation must stay visible");
        require(rendered.fileLinks().size() == 1, "Exactly one link must be rendered: " + source);
        var link = rendered.fileLinks().getFirst();
        require(link.target().equals(target), "Unexpected file target: " + link.target());
        require(source.substring(link.start(), link.start() + link.length()).equals(target),
                "Only the actual path and location must be clickable");
    }

    private static void verifyTables() {
        String source = "Intro\r\n\r\n名前 | 場所 | Note\r\n:--- | ---: | :---:\r\n"
                + "| 日本語 | [ソース](src/Example.java:42) | `a\\|b` |\r\n"
                + "| 空欄 | |\r\n\r\nDone";
        var rendered = ConversationMarkdown.render(source, true);
        var table = rendered.tables().getFirst();
        require(table.rows().size() == 3 && table.rows().getFirst().size() == 3,
                "A header and both body rows must be recognized");
        require(!rendered.text().contains("---") && rendered.text().endsWith("\r\nDone"),
                "Delimiter rows must be hidden and following text must survive CRLF projection");
        require(table.rows().getLast().size() == 2 && table.rows().getLast().get(1).length() == 0,
                "An explicit empty cell must remain empty and an absent trailing cell needs no placeholder");
        var link = rendered.fileLinks().getFirst();
        var code = rendered.codeRanges().getFirst();
        require(rendered.text().substring(link.start(), link.start() + link.length()).equals("ソース")
                        && link.target().equals("src/Example.java:42"),
                "Cell links must use the projected UTF-16 offsets and original targets");
        require(rendered.text().substring(code.start(), code.start() + code.length()).equals("a|b"),
                "An escaped pipe inside inline code must remain part of the cell");

        String malformed = "| A | B |\n| --- |\n| C | D |";
        require(ConversationMarkdown.render(malformed, true).text().equals(malformed),
                "A mismatched delimiter row must remain readable as Markdown");
        String tableSource = "| A | B |\n| --- | --- |\n| C | D |";
        for (String fence : new String[] { "```", "~~~", "````" }) {
            var fenced = ConversationMarkdown.render(fence + "\n" + tableSource + "\n" + fence, true);
            require(fenced.tables().isEmpty() && fenced.text().contains(tableSource),
                    "Fenced examples must remain literal Markdown");
        }
        require(ConversationMarkdown.render(tableSource).tables().isEmpty(),
                "Non-conversation projections must keep the existing Markdown display");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
