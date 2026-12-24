package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Event;

import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript;

public final class ChatTranscriptRendererTestMain {
    private ChatTranscriptRendererTestMain() {
    }

    public static void main(String[] args) {
        require("0s".equals(ChatTranscriptRenderer.formatElapsed(999L)), "Sub-second duration must show 0s");
        require("1m12s".equals(ChatTranscriptRenderer.formatElapsed(72_345L)),
                "Minute duration must use the requested 1m12s format");
        require("1h1m1s".equals(ChatTranscriptRenderer.formatElapsed(3_661_999L)),
                "Hour duration must remain compact");
        require(ChatTranscriptRenderer.isAtEnd(90, 100, 10), "Exact scrollbar end must follow output");
        require(ChatTranscriptRenderer.isAtEnd(89, 100, 10), "One-unit rounding gap must still count as end");
        require(!ChatTranscriptRenderer.isAtEnd(88, 100, 10), "Scrolled-up viewport must not auto-scroll");
        require(ChatTranscriptRenderer.shouldFollowTail(true, false, 90, 100, 10),
                "Enabled tail following must work at the exact end");
        require(!ChatTranscriptRenderer.shouldFollowTail(false, false, 90, 100, 10),
                "The explicit Follow output switch must disable automatic scrolling");
        require(ChatTranscriptRenderer.shouldFollowTail(true, true, 90, 100, 10),
                "Follow output must remain the only automatic-scroll permission flag");
        require(ChatTranscriptRenderer.shouldFollowTail(true, false, 70, 100, 10),
                "Enabled following must move to new output even from an older viewport");
        require(!ChatTranscriptRenderer.shouldFollowTail(false, false, 70, 100, 10),
                "Disabled following must prohibit automatic scrolling at every scrollbar position");
        require(ChatTranscriptRenderer.activitySectionStart(40, false) == 24,
                "Expanded Thinking must default to the latest sixteen summary rows");
        require(ChatTranscriptRenderer.activitySectionStart(40, true) == 0,
                "Show all rows must expose the complete retained summary history");
        require(ChatTranscriptRenderer.targetTranscriptLines(640, 16) == 160,
                "The normal transcript target must track roughly four visible viewports");
        require(ChatTranscriptRenderer.maxTranscriptLines(640, 16) == 240,
                "The transcript hard line window must track roughly six visible viewports");
        require(ChatTranscriptRenderer.targetTranscriptLines(0, 16) == 80,
                "An unlaid-out view must still use a bounded minimum transcript window");
        require(ChatTranscriptRenderer.isCopyableRole(Role.USER),
                "User prompts must expose a per-message copy action");
        require(ChatTranscriptRenderer.isCopyableRole(Role.ASSISTANT),
                "Codex answers must expose a per-message copy action");
        require(ChatTranscriptRenderer.isCopyableRole(Role.PLAN),
                "Plan answers must expose a per-message copy action");
        require(ChatTranscriptRenderer.isCopyableRole(Role.SYSTEM),
                "System diagnostics must expose a copy action too");
        require(!ChatTranscriptRenderer.isCopyableRole(Role.REASONING)
                        && !ChatTranscriptRenderer.isCopyableRole(Role.COMMAND),
                "Thinking and command activity must not add per-message copy actions");

        List<Message> history = new ArrayList<>();
        for (int index = 0; index < 20; index++) {
            history.add(new Message(Role.ASSISTANT, String.valueOf(index).repeat(20_000)));
        }
        int start = ChatTranscriptRenderer.historyMessageStart(history);
        require(start > 0, "Large resumed histories must render a bounded newest window");
        require(start < history.size(), "The newest history message must remain visible");

        List<Message> manySmallMessages = new ArrayList<>();
        for (int index = 0; index < 200; index++) {
            manySmallMessages.add(new Message(Role.ASSISTANT, "message " + index));
        }
        require(ChatTranscriptRenderer.historyMessageStart(manySmallMessages) == 170,
                "Resumed history must cap the number of rendered message blocks as well as characters");

        String source = "HEAD" + "x".repeat(100) + "TAIL";
        String compact = ChatTranscriptRenderer.compactForView(source, 4, 4);
        require(compact.startsWith("HEAD"), "Compaction must preserve the beginning");
        require(compact.endsWith("TAIL"), "Compaction must preserve the latest section");
        require(compact.length() < source.length(), "Compaction must reduce rendered text");

        String budgeted = ChatTranscriptRenderer.compactToBudget("a".repeat(10_000), 1_024);
        require(budgeted.length() <= 1_024,
                "A completed stream must fit the remaining transcript rendering budget");

        TurnActivityTracker.SectionSummary command = new TurnActivityTracker.SectionSummary(
                "command-1", "Command", "$ mvn test", false, false, true);
        String collapsedOperation = ChatTranscriptRenderer.activitySectionRow(command, false);
        require(collapsedOperation.startsWith("▶ … Command"),
                "Expanded Thinking must initially render only a compact operation row");
        require(collapsedOperation.contains("$ mvn test"),
                "Operation rows must expose enough summary text to understand current work");
        String expandedOperation = ChatTranscriptRenderer.activitySectionRow(command, true);
        require(expandedOperation.startsWith("▼ … Command"),
                "Nested operation disclosure must clearly show its expanded state");
        verifyLiveTurnChronology();
        verifyMultilineUserAlignment();
        verifySteeringFooter();
        verifyQuestionAndHistoryActions();
        verifyInterleavedHistory();
        verifyFileLinkActivation();
        verifyChangedFileActions();
        verifyLateChangedFileSummary();
        verifyUnifiedChangedFiles();
        verifyShortFileLabels();
        verifySummarizedChangedFiles();
        verifyEmptyAndEarlierTurnBackfill();
        verifyConversationOnlyFullHistory();
        verifyCopyUsesOriginalText();
        verifyDisplayPage();
        verifyRestoredActivity();
        verifyRestoredActivityBackfill();
        verifyConversationPageBounds();
        verifyNonCopyableStreams();
        verifyClippedMessage();
        verifyAssistantTables();
        verifyTablesWithAutoHidingScrollBar();
        verifyScrollStateAfterHistoryShrink();
        System.out.println("CHAT TRANSCRIPT WINDOWING AND INPUT-PRIORITY TEST PASSED");
    }

    private static void verifyDisplayPage() {
        StyledText output = new StyledText();
        try (var renderer = new ChatTranscriptRenderer(output, null, null)) {
            renderer.setConversationOnly(true);
            for (int index = 0; index < 80; index++) renderer.appendUser("request " + index);
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "partial");
            var first = renderer.displayPage(0, 3);
            require(first.total() == 81 && first.start() == 78
                    && first.rows().getFirst().source().equals("request 78")
                    && !first.rows().getLast().markdown(), "Bound snapshots; leave the live tail unparsed");
            var older = renderer.displayPage(first.start(), 3);
            require(older.rows().getLast().source().equals("request 77"), "No page overlap or gaps");
            renderer.finishStreaming(Role.ASSISTANT, "Codex", "authoritative");
            var last = renderer.displayPage(0, 3).rows().getLast();
            require(last.id() == first.rows().getLast().id() && last.markdown()
                    && last.source().equals("authoritative"), "Replace the same stream with the final answer");
            renderer.clear();
            require(renderer.displayEpoch() != first.epoch(), "Invalidate action owners on clear");
            renderer.setConversationOnly(false);
            renderer.appendActivity(2020L, List.of(new Message(Role.SYSTEM, "a detail")));
            var activity = renderer.displayPage(0, 5).rows().getFirst();
            activity.actions().getFirst().invoke().run();
            require(renderer.displayPage(0, 5).rows().getFirst().id() == activity.id(),
                    "Activity controls address the same block");
        }
    }

    private static void verifyRestoredActivity() {
        var prompt = Map.of("type", "userMessage", "content", List.of(Map.of("type", "text", "text", "Request")));
        var answer = Map.of("type", "agentMessage", "text", "Reply");
        var history = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot("test", "", "", "", "",
                List.of(Map.of("id", "timing", "items", List.of(prompt,
                                Map.of("type", "reasoning", "summary", List.of()), answer)),
                        Map.of("id", "recorded", "items", List.of(prompt,
                                Map.of("type", "agentMessage", "phase", "commentary", "text", "**Checking**"),
                                Map.of("type", "commandExecution", "command", "example",
                                        "aggregatedOutput", "Result"), answer))), Map.of());
        StyledText text = new StyledText();
        try (var renderer = new ChatTranscriptRenderer(text, null, null)) {
            var turns = jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.turns(history);
            renderer.renderTurns(turns, id -> "timing".equals(id) ? 29_000L : -1L);
            var rows = renderer.displayPage(0, 10).rows();
            var timing = rows.get(1);
            require(timing.role().equals("activity") && timing.label().equals("Thinking...  ·  29s")
                    && timing.actions().isEmpty(), "A duration alone must not offer zero operations or an empty button");
            int offset = text.getText().indexOf("Thinking...");
            text.setSelection(offset, offset);
            Event enter = new Event();
            enter.type = SWT.KeyDown;
            enter.keyCode = SWT.CR;
            enter.doit = true;
            text.notifyListeners(SWT.KeyDown, enter);
            require(enter.doit && text.getText().indexOf("Hide details") < 0,
                    "An elapsed-only SWT header must not be a keyboard target");
            var recorded = rows.get(4);
            require(recorded.actions().size() == 1, "Retained activity must remain expandable without timing");
            recorded.actions().getFirst().invoke().run();
            var open = renderer.displayPage(0, 10).rows().get(4);
            assertOrdered(open.source(), "**Checking**", "$ example");
            require(open.actions().size() == 2, "Only the multi-line operation needs a nested disclosure");
            open.actions().getLast().invoke().run();
            require(renderer.displayPage(0, 10).rows().get(4).source().contains("Result"),
                    "The WebView detail action must render the restored command output");
            open.actions().getFirst().invoke().run();
            require(renderer.displayPage(0, 10).rows().get(4).source().isEmpty(), "Closing removes operation details");
            renderer.renderTurns(turns.subList(0, 1), id -> -1L);
            require(renderer.displayPage(0, 10).rows().size() == 2, "No activity or timing means no card");
            renderer.clear();
            renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
            require(renderer.displayPage(0, 10).rows().getFirst().actions().isEmpty(), "No empty live disclosure");
            var first = new TurnActivityTracker.SectionSummary("cmd", "Command", "example", true, false, false);
            renderer.updateActivity(100L, new TurnActivityTracker.Snapshot(1L, List.of(first)));
            require(renderer.displayPage(0, 10).rows().getFirst().actions().size() == 1,
                    "The first operation must enable details without waiting for the next second");
            renderer.displayPage(0, 10).rows().getFirst().actions().getFirst().invoke().run();
            renderer.updateActivity(150L, TurnActivityTracker.Snapshot.empty());
            require(renderer.displayPage(0, 10).rows().getFirst().source().isEmpty(),
                    "Losing the final operation must also clear any expanded body");
            renderer.completeActivity(200L, TurnActivityTracker.Snapshot.empty());
            require(renderer.displayPage(0, 10).rows().getFirst().actions().isEmpty(),
                    "Completion with no retained activity must remove stale controls");
        }
    }

    private static void verifyRestoredActivityBackfill() {
        var user = new Message(Role.USER, "Question");
        var answer = new Message(Role.ASSISTANT, "Answer");
        var operations = new ArrayList<Message>();
        String output = "$ command\n" + "a".repeat(1_500) + "_END";
        operations.add(new Message(Role.COMMAND, output));
        for (int i = 1; i < 8; i++) operations.add(new Message(Role.REASONING, "step " + i));
        var turn = new TurnTranscript("commands", List.of(user), operations, List.of(answer));
        try (var renderer = new ChatTranscriptRenderer(new StyledText(), null, null)) {
            renderer.renderTurns(List.of(turn), id -> 29_000L);
            var closed = renderer.displayPage(0, 10).rows().get(1);
            closed.actions().getFirst().invoke().run();
            renderer.displayPage(0, 10).rows().get(1).actions().getLast().invoke().run();
            var expanded = renderer.displayPage(0, 10).rows().get(1);
            require(expanded.source().contains("a".repeat(1_500) + "_END"),
                    "Short operations must leave their unused detail budget for the longer command");
            var file = new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("late.txt", "add");
            renderer.setTurnChangesProvider((id, files) -> new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                    jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, List.of(file)), null);
            renderer.refreshFileChangesForVisibleTurns();
            var rows = renderer.displayPage(0, 10).rows();
            require(rows.getLast().role().equals("changes") && rows.get(1).id() == closed.id()
                    && rows.get(1).source().equals(expanded.source()),
                    "Late file records must not replace the open operation or its nested output");
        }
    }

    private static void verifyConversationPageBounds() {
        // The renderer budgets 32 extra characters per message. Test the
        // 4M boundary without drawing millions of characters in the SWT stub.
        List<Message> tail = new ArrayList<>();
        int remaining = 4_000_000 - 32;
        for (int i = 0; i < 65; i++) {
            Message row = new Message(i % 2 == 0 ? Role.USER : Role.ASSISTANT, "entry-" + i);
            tail.add(row);
            remaining -= row.text().length() + 32;
        }
        List<Message> history = new ArrayList<>(tail);
        history.addFirst(new Message(Role.USER, "x".repeat(remaining - 1)));
        require(ChatTranscriptRenderer.conversationMessageStart(history) == 0,
                "One character under the budget must retain all messages");
        history.set(0, new Message(Role.USER, "x".repeat(remaining)));
        require(ChatTranscriptRenderer.conversationMessageStart(history) == 0,
                "An exact-budget conversation must not have an omission row");
        history.set(0, new Message(Role.USER, "x".repeat(remaining + 1)));
        require(ChatTranscriptRenderer.conversationMessageStart(history) == 1,
                "The first message exceeding the history budget is omitted");
        var oversized = new Message(Role.USER, "x".repeat(4_000_000));
        try (var renderer = new ChatTranscriptRenderer(new StyledText(), null, null)) {
            renderer.setConversationOnly(true);
            for (boolean omitted : new boolean[] { false, true }) {
                renderer.render(omitted ? history : tail);
                int prefix = omitted ? 1 : 0;
                int total = prefix + tail.size();
                for (int end = 0; end <= total + 1; end++) {
                    int expectedEnd = end == 0 ? total : Math.min(end, total);
                    for (int size : new int[] { 1, 31, 32, 33, total }) {
                        var page = renderer.displayPage(end, size);
                        int start = Math.max(0, expectedEnd - size);
                        require(page.total() == total && page.start() == start
                                && page.rows().size() == expectedEnd - start, "Wrong conversation page bounds");
                        for (int index = start; index < expectedEnd; index++) {
                            var row = page.rows().get(index - start);
                            if (index < prefix) {
                                require(row.role().equals("history") && row.actions().size() == 1,
                                        "The actionable omission notice occupies only index 0");
                            } else {
                                var expected = tail.get(index - prefix);
                                require(row.source().equals(expected.text()) && row.role().equals(
                                        expected.role().name().toLowerCase(java.util.Locale.ROOT)),
                                        "Conversation page skipped or repeated a message at index " + index);
                            }
                        }
                    }
                }
                List<String> reconstructed = new ArrayList<>();
                int endExclusive = 0;
                do {
                    var part = renderer.displayPage(endExclusive, 32);
                    require(!part.rows().isEmpty() && (endExclusive == 0 || part.start() < endExclusive),
                            "Backward paging must always make progress");
                    reconstructed.addAll(0, part.rows().stream().map(TranscriptDisplay.Row::source).toList());
                    endExclusive = part.start();
                } while (endExclusive != 0);
                require(reconstructed.size() == total && (!omitted || reconstructed.getFirst().isEmpty())
                        && reconstructed.subList(prefix, total).equals(tail.stream().map(Message::text).toList()),
                        "Three consecutive pages must reconstruct the exact history without duplicates or gaps");
                var last = renderer.displayPage(0, 1).rows().getFirst();
                require(last.source() == renderer.displayPage(total, 32).rows().getLast().source(),
                        "Finalized messages must retain their original immutable source across pages");
                for (int count : new int[] { 31, 32, 33, 63, 64, 65 }) {
                    var sample = new ArrayList<>(tail.subList(0, count - prefix));
                    if (omitted) sample.addFirst(oversized);
                    renderer.render(sample);
                    verifyConversationNavigation(renderer, count, omitted);
                }
            }
        }
    }

    private static void verifyConversationNavigation(ChatTranscriptRenderer renderer, int count, boolean omitted) {
        var all = renderer.displayPage(0, count).rows();
        require(all.size() == count && all.getFirst().role().equals(omitted ? "history" : "user"),
                "A history notice must count as one row only when displayed");
        var expected = all.stream().map(row -> Long.toString(row.id())).toList();
        var paging = new WebTranscriptPaging(renderer, () -> { });
        int lastStep = 2 * ((count - 1) / 32);
        // Invoke the actual previous and next callbacks, not just displayPage().
        for (int step = 0; step <= lastStep; step++) {
            int end = count - 32 * Math.min(step, lastStep - step);
            int start = Math.max(0, end - 32);
            var packet = new HashMap<String, Object>();
            var actions = new HashMap<String, Runnable>();
            paging.project(packet, actions);
            List<String> ids = new ArrayList<>();
            Map<String, Runnable> navigation = new HashMap<>();
            for (Object item : (List<?>) packet.get("rows")) {
                var row = (Map<?, ?>) item;
                String key = (String) row.get("id");
                if (key.equals("earlier") || key.equals("later")) {
                    var action = (Map<?, ?>) ((List<?>) row.get("actions")).getFirst();
                    navigation.put(key, actions.get(action.get("id")));
                } else ids.add(key);
            }
            require(ids.equals(expected.subList(start, end))
                    && navigation.containsKey("earlier") == (start > 0)
                    && navigation.containsKey("later") == (end < count),
                    "Wrong page after navigating at boundary " + count + ", step " + step);
            if (step != lastStep) navigation.get(step < lastStep / 2 ? "earlier" : "later").run();
        }
        require(paging.atLatest(), "Navigation must return to the latest page");
    }

    private static void verifyNonCopyableStreams() {
        for (Role role : List.of(Role.COMMAND, Role.REASONING, Role.FILES)) {
            StyledText output = new StyledText();
            try (var renderer = new ChatTranscriptRenderer(output, null, null)) {
                renderer.appendUser("old-" + "a".repeat(7_800));
                renderer.appendActivity(1_000L, List.of(new Message(Role.SYSTEM, "prior activity details")));
                String prompt = "kept-" + "b".repeat(4_800);
                renderer.appendUser(prompt);
                renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
                renderer.beginStreaming(role, "tool header");
                var initial = renderer.displayPage(0, 10);
                var tool = initial.rows().get(initial.total() - 2);
                require(!tool.copyable() && tool.actions().isEmpty() && !tool.markdown()
                        && tool.source().isEmpty(), "A non-copyable stream has its own empty row before its first delta");

                // Expand a block before this stream, then force a trim while the
                // live activity footer still follows the message being updated.
                initial.rows().get(1).actions().getFirst().invoke().run();
                renderer.appendStreaming(role, "tool header", "partial-" + "z".repeat(3_900));
                renderer.appendStreaming(role, "tool header", "-tail");
                var live = renderer.displayPage(0, 10);
                var delta = live.rows().get(live.total() - 2);
                require(live.rows().getFirst().role().equals("history") && live.rows().getFirst().actions().size() == 1
                        && delta.id() == tool.id() && delta.source().endsWith("-tail") && !delta.markdown(),
                        "Trimming must preserve the streaming block, its deltas and the history action");
                String before = output.getText();
                assertOrdered(before, "kept-", "tool header", "partial-", "-tail", "Thinking...");
                require(!before.contains("old-") && renderer.messageTextAt(before.indexOf("partial-")).isEmpty(),
                        "No per-message copy target for tool deltas after trimming");
                renderer.finishStreaming(role, "tool header", "final-tool-output");
                renderer.appendAssistant("next-answer");
                var complete = renderer.displayPage(0, 10);
                var finished = complete.rows().get(complete.total() - 3);
                require(finished.id() == tool.id() && finished.source().equals("final-tool-output")
                        && !finished.copyable() && finished.actions().isEmpty(),
                        "The authoritative non-copyable result must replace the original stream in place");
                String after = output.getText();
                assertOrdered(after, "kept-", "tool header", "final-tool-output", "next-answer", "Thinking...");
                require(!after.contains("partial-") && renderer.messageTextAt(after.indexOf("tool header")).isEmpty()
                        && renderer.messageTextAt(after.indexOf("final-tool-output")).isEmpty()
                        && renderer.messageTextAt(after.indexOf("kept-")).equals(prompt)
                        && renderer.messageTextAt(after.indexOf("next-answer")).equals("next-answer")
                        && renderer.copyableMessageTexts().equals(List.of(prompt, "next-answer"))
                        && !renderer.conversationText().contains("final-tool-output"),
                        "Neighboring copy offsets must survive tool output, activity movement and trimming");
                renderer.clear();
                renderer.setConversationOnly(true);
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "start");
                renderer.appendStreaming(role, "tool header", "hidden");
                renderer.finishStreaming(role, "tool header", "hidden-final");
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "-end");
                renderer.finishStreaming();
                require(renderer.copyableMessageTexts().equals(List.of("start-end")),
                        "A hidden tool completion must not replace or split a visible assistant stream");
            }
        }
    }

    private static void verifyClippedMessage() {
        for (Role role : List.of(Role.USER, Role.ASSISTANT, Role.COMMAND)) {
            StyledText output = new StyledText();
            try (var renderer = new ChatTranscriptRenderer(output, null, null)) {
                String full = "first-line\n" + "複数行の回答\n".repeat(500) + "last-line";
                if (role == Role.USER) renderer.appendUser(full);
                else {
                    renderer.appendStreaming(role, null, "pending");
                    renderer.finishStreaming(role, null, full);
                }
                String clipped = output.getText();
                require(clipped.contains("last-line") && !clipped.contains("first-line")
                        && output.getLineCount() < 320, "SWT keeps only a bounded tail of the long message");
                var page = renderer.displayPage(0, 32);
                require(page.total() == 2 && page.rows().getFirst().role().equals("history")
                        && page.rows().getLast().source().equals(full),
                        "An SWT cut inside a message must retain its complete Java row for WebView");
                require(renderer.messageTextAt(clipped.indexOf("last-line")).equals(role == Role.COMMAND ? "" : full),
                        "Copy must still refer to the surviving message and respect its role");
                renderer.appendAssistant("newer-line\n".repeat(500) + "newer-end");
                var next = renderer.displayPage(0, 32);
                require(next.total() == 2 && next.rows().getLast().source().endsWith("newer-end")
                        && !output.getText().contains("last-line"),
                        "Remove the retained block once its last visible line is evicted");
            }
        }
    }

    private static void verifyAssistantTables() {
        StyledText output = new StyledText();
        List<ConversationMarkdown.FileLink> opened = new ArrayList<>();
        String markdown = "| 名前 | Location |\n| --- | --- |\n"
                + "| 日本語 | [example](src/Example.java:7) |\n";
        try (var renderer = new ChatTranscriptRenderer(output, null, null, opened::add)) {
            renderer.appendStreaming(Role.ASSISTANT, "Codex", markdown);
            require(output.getText().contains("| --- | --- |"), "Partial answers keep the incoming Markdown");
            renderer.finishStreaming(Role.ASSISTANT, "Codex", markdown);
            String body = output.getText();
            require(body.contains("名前\t│ Location") && !body.contains("| --- |"),
                    "Final answers must project table headers and hide the delimiter");
            int headerLine = output.getLineAtOffset(body.indexOf("名前"));
            int[] wideStops = output.getLineTabStops(headerLine);
            require(java.util.Arrays.equals(wideStops, output.getLineTabStops(headerLine + 1)),
                    "The header and body must use the same column boundary");
            output.setSize(90, 600);
            require(!java.util.Arrays.equals(wideStops, output.getLineTabStops(headerLine)),
                    "A narrow pane must release the aligned tab stops");
            output.setSize(800, 600);
            require(java.util.Arrays.equals(wideStops, output.getLineTabStops(headerLine))
                            && output.getText().equals(body),
                    "Resizing back must realign the table without rewriting the transcript");
            Event click = new Event();
            click.x = body.indexOf("example");
            click.stateMask = SWT.MOD1;
            click.button = 1;
            output.notifyListeners(SWT.MouseDown, click);
            require(opened.size() == 1 && opened.getFirst().target().equals("src/Example.java:7"),
                    "A link within a table must use the normal transcript link action");
            require(renderer.copyableMessageTexts().equals(List.of(markdown)),
                    "Message copy must retain the original Markdown table");

            renderer.render(List.of(new Message(Role.USER, markdown), new Message(Role.PLAN, markdown)));
            require(output.getText().contains("| --- | --- |") && output.getText().contains("名前\t│ Location"),
                    "History replay renders Plan tables and retains the user's Markdown");
        }
    }

    /** SWT sends Resize from inside setLineTabStops when it hides and shows the scroll bar. */
    private static void verifyTablesWithAutoHidingScrollBar() {
        String markdown = "| Name | Location |\n| --- | --- |\n| first | second |\n";
        for (int barWidth : new int[] {0, 15}) {
            for (int width = 60; width <= 400; width++) {
                StyledText output = new StyledText();
                output.autoHideScrollBar(barWidth);
                try (var renderer = new ChatTranscriptRenderer(output, null, null)) {
                    renderer.render(List.of(new Message(Role.ASSISTANT, markdown + "\ntext\n\n" + markdown)));
                    int first = output.getLineAtOffset(output.getText().indexOf("Name"));
                    int second = output.getLineAtOffset(output.getText().lastIndexOf("Name"));
                    int[] aligned = output.getLineTabStops(first);
                    output.setSize(width, 600);
                    boolean kept = java.util.Arrays.equals(aligned, output.getLineTabStops(first));
                    require(kept == java.util.Arrays.equals(aligned, output.getLineTabStops(second)),
                            "Equal tables must settle on the same layout at width " + width);
                    require(!kept || aligned[0] < output.getClientArea().width - 32,
                            "Aligned columns must fit beside the scroll bar at width " + width);
                    require(width > 60 || !kept, "A narrow pane must release the aligned tab stops");
                    output.setSize(800, 600);
                    require(java.util.Arrays.equals(aligned, output.getLineTabStops(first)),
                            "Resizing back must realign the table");
                }
            }
        }
    }

    private static void verifyScrollStateAfterHistoryShrink() {
        StyledText output = new StyledText();
        List<Message> history = new ArrayList<>();
        for (int index = 0; index < 30; index++) {
            history.add(new Message(Role.USER, ("History line " + index + "\n").repeat(25)));
        }
        // Registered before the renderer to model StyledText's own MouseMove listener.
        boolean[] validOnMouseMove = {false};
        output.addListener(SWT.MouseMove, event -> validOnMouseMove[0] =
                output.getTopIndex() >= 0 && output.getTopIndex() < output.getLineCount());
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            renderer.setConversationOnly(true);
            renderer.render(history);
            int oldTop = output.getTopIndex();
            int oldLines = output.getLineCount();
            require(oldTop > 0, "The transcript must be scrolled before trimming");

            renderer.setConversationOnly(false);
            output.setRedraw(false);
            try {
                renderer.appendAssistant("Latest answer");
            } finally {
                output.setRedraw(true);
            }
            require(output.getLineCount() < oldLines && oldTop >= output.getLineCount(),
                    "Trimming must remove enough lines to invalidate the previous viewport");
            require(output.getTopIndex() < output.getLineCount()
                            && output.getText().contains("Latest answer")
                            && output.getText().contains("[view.history.details]"),
                    "Trimming must keep the viewport, newest answer and omission notice valid");
            output.notifyListeners(SWT.MouseMove, new Event());
            require(validOnMouseMove[0], "MouseMove must see a valid viewport after trimming");

            // Simulate an already-corrupt SWT viewport while retaining the rendered text.
            String trimmed = output.getText();
            output.setTopIndex(oldTop);
            output.notifyListeners(SWT.MouseMove, new Event());
            require(validOnMouseMove[0] && output.getText().equals(trimmed),
                    "The display filter must restore state before older widget listeners, preserving text");

            renderer.clear();
            output.notifyListeners(SWT.MouseMove, new Event());
            require(validOnMouseMove[0] && output.getText().isEmpty(),
                    "Clearing a scrolled transcript must reset the viewport");
        }
        output.setTopIndex(10);
        output.notifyListeners(SWT.MouseMove, new Event());
        require(!validOnMouseMove[0], "Closing the renderer must remove its display filter");
    }

    private static void verifyFileLinkActivation() {
        StyledText output = new StyledText();
        List<String> opened = new ArrayList<>();
        String target = "hive/src/main/java/jp/updateit/hive/controller/api/post/sharepublic/"
                + "RegisterpasswordController.java:42";
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null,
                link -> opened.add(link.target()))) {
            renderer.appendAssistant("Updated `" + target + "` for the requested change.");
            int offset = output.getText().indexOf(target) + 8;
            require(offset > 8, "The file reference must be visible in the assistant response");

            org.eclipse.swt.widgets.Event single = new org.eclipse.swt.widgets.Event();
            single.button = 1;
            single.x = offset;
            output.notifyListeners(SWT.MouseDown, single);
            require(opened.isEmpty(), "Single-click must preserve text selection");

            org.eclipse.swt.widgets.Event doubleClick = new org.eclipse.swt.widgets.Event();
            doubleClick.button = 1;
            doubleClick.x = offset;
            output.notifyListeners(SWT.MouseDoubleClick, doubleClick);
            require(opened.equals(List.of(target)), "Double-click must open the referenced file exactly once");
            require(!doubleClick.doit, "Handled double-click must not select a word instead");

            org.eclipse.swt.widgets.Event shortcut = new org.eclipse.swt.widgets.Event();
            shortcut.button = 1;
            shortcut.x = offset;
            shortcut.stateMask = SWT.MOD1;
            output.notifyListeners(SWT.MouseDown, shortcut);
            require(opened.equals(List.of(target, target)), "Ctrl/Command+click must remain supported");

            output.setSelection(offset, offset);
            org.eclipse.swt.widgets.Event enter = new org.eclipse.swt.widgets.Event();
            enter.type = SWT.KeyDown;
            enter.keyCode = SWT.CR;
            output.notifyListeners(SWT.KeyDown, enter);
            require(opened.equals(List.of(target, target, target)), "Enter on a file link must open it");
            require(!enter.doit, "Enter must be consumed once the file is opened");

            org.eclipse.swt.widgets.Event outside = new org.eclipse.swt.widgets.Event();
            outside.button = 1;
            outside.x = 0;
            output.notifyListeners(SWT.MouseDoubleClick, outside);
            require(opened.size() == 3, "Double-click outside file links must not open any file");
        }
        org.eclipse.swt.widgets.Event afterClose = new org.eclipse.swt.widgets.Event();
        afterClose.button = 1;
        afterClose.x = output.getText().indexOf(target) + 1;
        output.notifyListeners(SWT.MouseDoubleClick, afterClose);
        require(opened.size() == 3, "Closing a renderer must remove its double-click listener");
        verifyRestoredFileLinkOrder();
    }

    private static void verifyRestoredFileLinkOrder() {
        StyledText output = new StyledText();
        List<String> opened = new ArrayList<>();
        String earlier = "src/Earlier.java:42";
        String other = "src/Other.java:3";
        String later = "src/Later.java:17";
        try (var renderer = new ChatTranscriptRenderer(output, null, null, link -> opened.add(link.target()))) {
            var prompt = new Message(Role.USER, "Check the result");
            var command = new Message(Role.COMMAND, "$ check files\nFirst " + earlier + "\nSecond " + other);
            var answer = new Message(Role.ASSISTANT, "Updated " + later);
            renderer.renderTurns(List.of(new TurnTranscript("test", List.of(prompt), List.of(command), List.of(answer))),
                    id -> -1L);
            int before = output.getText().indexOf(later);
            require(before >= 0, "The answer's file reference is present before expanding details");
            renderer.displayPage(0, 10).rows().get(1).actions().getFirst().invoke().run();
            renderer.displayPage(0, 10).rows().get(1).actions().getLast().invoke().run();
            require(output.getText().lastIndexOf(earlier) >= 0 && output.getText().indexOf(later) > before,
                    "Expanding the earlier command shifts the answer's file reference");
            for (String target : List.of(earlier, other, later)) {
                int offset = output.getText().lastIndexOf(target);
                require(offset >= 0, "Rendered reference: " + target);
                output.setSelection(offset + 4, offset + 4);
                Event enter = new Event();
                enter.type = SWT.KeyDown;
                enter.keyCode = SWT.CR;
                output.notifyListeners(SWT.KeyDown, enter);
            }
            require(opened.equals(List.of(earlier, other, later)),
                    "The binary lookup must find both inserted references and the shifted later reference: " + opened);
        }
    }

    private static void verifyConversationOnlyFullHistory() {
        List<TurnTranscript> history = new ArrayList<>();
        for (int index = 0; index < 40; index++) {
            Message user = new Message(Role.USER, "INPUT_" + index);
            Message thinking = new Message(Role.REASONING, "THINKING_" + index);
            Message command = new Message(Role.COMMAND, "COMMAND_" + index);
            Message answer = new Message(Role.ASSISTANT, "ANSWER_" + index + " " + "x".repeat(2_000));
            Message tool = new Message(Role.SYSTEM, "TOOL_" + index);
            history.add(new TurnTranscript("turn-" + index, List.of(user), List.of(thinking, command, tool),
                    List.of(answer), List.of(user, thinking, command, tool, answer)));
        }
        StyledText output = new StyledText();
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            renderer.setConversationOnly(true);
            renderer.renderTurns(history, id -> 1_000L);
            String rendered = output.getText();
            require(rendered.contains("INPUT_0") && rendered.contains("ANSWER_0 ")
                            && rendered.contains("INPUT_39") && rendered.contains("ANSWER_39 "),
                    "Conversation only must render the whole history, oldest input and answer included");
            require(!rendered.contains("THINKING_") && !rendered.contains("COMMAND_")
                            && !rendered.contains("TOOL_") && !rendered.contains("[view.history.details]"),
                    "Conversation only must hide thinking, commands, tool calls and omission notices");
            require(rendered.length() > 80_000, "Conversation only must not trim the transcript window");

            renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
            renderer.appendSystem("Thread", "LIVE_SYSTEM_ROW");
            renderer.appendStreaming(Role.REASONING, null, "LIVE_THINKING");
            renderer.appendStreaming(Role.ASSISTANT, null, "LIVE_ANSWER");
            renderer.finishStreaming(Role.ASSISTANT, null, "LIVE_ANSWER_FINAL");
            renderer.completeActivity(1_000L, TurnActivityTracker.Snapshot.empty());
            String live = output.getText();
            require(live.contains("LIVE_ANSWER_FINAL"), "Live answers must still stream in conversation only");
            require(!live.contains("LIVE_SYSTEM_ROW") && !live.contains("LIVE_THINKING"),
                    "Live activity and system rows must stay hidden in conversation only");
            String conversation = renderer.conversationText();
            require(conversation.startsWith("You:\nINPUT_0") && conversation.endsWith("Codex:\nLIVE_ANSWER_FINAL"),
                    "Copy conversation must contain only input/output in chronological order");
        }
    }

    private static void verifyCopyUsesOriginalText() {
        String longAnswer = "HEAD_MARKER " + "y".repeat(20_000) + " TAIL_MARKER";
        StyledText output = new StyledText();
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            renderer.appendUser("QUESTION");
            renderer.appendAssistant(longAnswer);
            renderer.appendSystem("Thread", "New thread");
            renderer.appendSystem("Notice", "Diagnostic");
            List<String> copyable = renderer.copyableMessageTexts();
            require(copyable.equals(List.of("QUESTION", longAnswer, "Diagnostic")),
                    "Copy keeps full input, answers and diagnostics, but not the thread placeholder");
            require(!output.getText().contains(" TAIL_MARKER") || output.getText().length() < longAnswer.length(),
                    "The normal view still compacts long answers on screen");
            int offset = output.getText().indexOf("Diagnostic");
            require("Diagnostic".equals(renderer.messageTextAt(offset)),
                    "Copy this message must resolve the diagnostic under the pointer");
            require(renderer.messageTextAt(output.getText().indexOf("New thread")).isEmpty(),
                    "The thread placeholder must not expose an individual copy action");

            renderer.setAutoScrollEnabled(false);
            renderer.appendStreaming(Role.ASSISTANT, null, "STREAMED_WHILE_NOT_FOLLOWING");
            List<String> streaming = renderer.copyableMessageTexts();
            require("STREAMED_WHILE_NOT_FOLLOWING".equals(streaming.get(streaming.size() - 1)),
                    "Copy during paused streaming must copy the received answer, not the paused placeholder");
        }
    }

    private static void verifyMultilineUserAlignment() {
        StyledText output = new StyledText();
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            renderer.appendUser("FIRST_INPUT_LINE\nSECOND_INPUT_LINE\n  INDENTED_CODE_LINE");
            require(output.getLineAlignment(0) == SWT.RIGHT,
                    "User header should retain its right-side identity");
            for (String marker : List.of("FIRST_INPUT_LINE", "SECOND_INPUT_LINE", "INDENTED_CODE_LINE")) {
                int offset = output.getText().indexOf(marker);
                require(offset >= 0 && output.getLineAlignment(output.getLineAtOffset(offset)) == SWT.LEFT,
                        "Multiline user body must be left aligned: " + marker);
            }
        }
    }

    private static void verifyLiveTurnChronology() {
        StyledText output = new StyledText();
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            // Normal send: the prompt exists before Thinking starts. Header updates
            // and streaming output must not change the text block order.
            renderer.appendUser("FIRST_PROMPT");
            renderer.updateActivity(0L, TurnActivityTracker.Snapshot.empty());
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "FIRST_ANSWER");
            renderer.completeActivity(1_400L, TurnActivityTracker.Snapshot.empty());
            renderer.finishStreaming();
            assertOrdered(output.getText(), "FIRST_PROMPT", "Thinking...", "FIRST_ANSWER");
            require(countOf(output.getText(), "Thinking...") == 1,
                    "Normal send must create exactly one Thinking block");

            renderer.appendUser("SECOND_PROMPT");
            renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "SECOND_ANSWER");
            renderer.finishStreaming();
            assertOrdered(output.getText(), "FIRST_ANSWER", "SECOND_PROMPT",
                    "SECOND_ANSWER", "Thinking...");
        }

        List<TurnTranscript> history = List.of(
                new TurnTranscript("older", List.of(new Message(Role.USER, "OLD_PROMPT")),
                        List.of(new Message(Role.REASONING, "Prior reasoning")),
                        List.of(new Message(Role.ASSISTANT, "OLD_ANSWER"))),
                new TurnTranscript("running", List.of(new Message(Role.USER, "LIVE_PROMPT")),
                        List.of(new Message(Role.COMMAND, "Already ran a tool")),
                        List.of(new Message(Role.ASSISTANT, "PARTIAL_ANSWER"))));
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            // Reopened active turn: the single live Thinking footer follows
            // already received responses, just like the original live view.
            renderer.renderTurnsWithActiveTurn(history, ignored -> 2_000L,
                    "running", "LIVE_PROMPT");
            renderer.updateActivity(0L, TurnActivityTracker.Snapshot.empty());
            String resumed = output.getText();
            assertOrdered(resumed, "OLD_PROMPT", "OLD_ANSWER", "LIVE_PROMPT",
                    "PARTIAL_ANSWER", "Thinking...");
            require(countOf(resumed, "LIVE_PROMPT") == 1,
                    "Reopening a persisted live turn must not duplicate the user prompt");
            require(countOf(resumed, "Thinking...") == 2,
                    "Reopening must create only one Thinking block per existing turn");
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "NEW_ANSWER_DELTA");
            renderer.completeActivity(3_000L, TurnActivityTracker.Snapshot.empty());
            renderer.finishStreaming();
            assertOrdered(output.getText(), "LIVE_PROMPT", "PARTIAL_ANSWER",
                    "Thinking...", "NEW_ANSWER_DELTA");

            // When thread/read has not seen the new turn, prior history must
            // remain intact and the local prompt must come before Thinking.
            renderer.renderTurnsWithActiveTurn(history, ignored -> 2_000L,
                    "not-yet-visible", "NEW_LOCAL_PROMPT");
            assertOrdered(output.getText(), "PARTIAL_ANSWER", "NEW_LOCAL_PROMPT", "Thinking...");
            require(countOf(output.getText(), "NEW_LOCAL_PROMPT") == 1,
                    "Pending turn must be inserted once after the saved history");

            // thread/read can also return a turn before its userMessage item.
            renderer.renderTurnsWithActiveTurn(List.of(new TurnTranscript("running",
                            List.of(), List.of(), List.of(new Message(Role.ASSISTANT, "EARLY_ANSWER")))),
                    ignored -> -1L, "running", "FALLBACK_PROMPT");
            assertOrdered(output.getText(), "FALLBACK_PROMPT", "EARLY_ANSWER", "Thinking...");

            renderer.renderTurnsWithActiveTurn(List.of(), ignored -> -1L,
                    null, "BRAND_NEW_PROMPT");
            assertOrdered(output.getText(), "BRAND_NEW_PROMPT", "Thinking...");
            require(countOf(output.getText(), "BRAND_NEW_PROMPT") == 1,
                    "A new run with no snapshot must still show its prompt");
        }
    }

    private static void verifySteeringFooter() {
        StyledText output = new StyledText();
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            renderer.appendUser("INITIAL_REQUEST");
            renderer.beginActivity(114_000L, TurnActivityTracker.Snapshot.empty());
            renderer.appendAssistant("QUESTION_TO_USER\n- CHOICE_ONE\n- CHOICE_TWO");
            renderer.appendUser("CHOICE_TWO");
            assertOrdered(output.getText(), "INITIAL_REQUEST", "QUESTION_TO_USER",
                    "You", "CHOICE_TWO", "Thinking...");
            require(countOf(output.getText(), "Thinking...") == 1,
                    "Steering must move, not duplicate, the live footer");
            require(output.getText().contains("1m54s"), "Moving must preserve elapsed time");
            output.setTopIndex(0);
            renderer.updateActivityElapsed(311_000L);
            require(output.getText().contains("5m11s"), "Moving must not restart the clock");
            for (int i = 0; i < 40; i++) {
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "chunk" + i + " ");
                assertOrdered(output.getText(), "chunk" + i, "Thinking...");
                renderer.updateActivityElapsed(312_000L + i * 1_000L);
            }
            renderer.finishStreaming(Role.ASSISTANT, "Codex", "AUTHORITATIVE_RESPONSE");
            assertOrdered(output.getText(), "CHOICE_TWO", "AUTHORITATIVE_RESPONSE", "Thinking...");
            require(!output.getText().contains("chunk0"), "Authoritative stream replacement must work before footer");
            renderer.setAutoScrollEnabled(false);
            output.setTopIndex(1);
            renderer.appendUser("ANOTHER_INSTRUCTION");
            require(output.getTopIndex() == 1, "Footer relocation must not force scrolling");
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "PAUSED_STREAM");
            renderer.finishStreaming(Role.ASSISTANT, "Codex", "FINAL_RESPONSE");
            assertOrdered(output.getText(), "ANOTHER_INSTRUCTION", "FINAL_RESPONSE", "Thinking...");
            renderer.completeActivity(400_000L, TurnActivityTracker.Snapshot.empty());
            assertOrdered(output.getText(), "ANOTHER_INSTRUCTION", "Thinking...", "FINAL_RESPONSE");
            require(countOf(output.getText(), "Thinking...") == 1, "Completion must not duplicate the moved panel");
        }
        // Window eviction must not delete the live footer or corrupt offsets.
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(output, null, null)) {
            renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
            for (int i = 0; i < 60; i++) {
                renderer.appendUser("PROMPT_" + i + "x".repeat(500));
                renderer.appendStreaming(Role.ASSISTANT, "Codex", "STREAM_" + i + "y".repeat(600));
                renderer.finishStreaming();
                renderer.updateActivityElapsed(i * 1_000L);
            }
            assertOrdered(output.getText(), "PROMPT_59", "STREAM_59", "Thinking...");
            require(countOf(output.getText(), "Thinking...") == 1, "Trimming must retain exactly one live panel");
            require(output.getCharCount() < 20_000, "A moving footer must not defeat transcript windowing");
        }
    }

    private static void verifyQuestionAndHistoryActions() {
        String question = "\u8a3a\u65ad\u7bc4\u56f2\u306f\u30b5\u30fc\u30d0\u30fc\u5074\u5b9f\u88c5\u307e\u3067\u542b\u3081\u3066\u9032\u3081\u3066\u3088\u3044\u3067\u3059\u304b\u3002"
                + "\u307e\u305a\u8abf\u67fb\u3057\u307e\u3059\u3002\n- client + server\n- client only";
        // Exact Japanese punctuation/wording shape from the reported screenshot.
        RequestUserInputSupport.Request parsed = TextQuestionSupport.parse(question);
        require(parsed != null && parsed.questions().get(0).options().size() == 2,
                "Plain Japanese question must expose both complete labels");
        require(!parsed.blocking(), "A prose question is not a blocking server request");
        require(TextQuestionSupport.parse("Changes:\n- first\n- second") == null,
                "An ordinary bullet list must not produce an answer action");
        require(TextQuestionSupport.parse("Which?\n```\n- A\n- B\n```") == null,
                "Code samples must not become answer requests");
        require(TextQuestionSupport.parse("Which?\n- A\n- A") == null,
                "Ambiguous repeated labels must not be offered");
        require(TextQuestionSupport.parse("Which?\n- A\n- B\nMore unrelated text") == null,
                "Do not fabricate questions from a partial list");
        String operations = "修正プランを確定するため、hive の運用構成を教えてください。"
                + "\n- 単一 JVM で稼働"
                + "\n- 複数 JVM／複数サーバーで稼働"
                + "\n- 構成によるため、両方を計画に含める";
        String upload = "公開共有アップロードに既定の最大ファイル容量がありますか。"
                + "\n- 既定値なし（計画に決定事項として記載）"
                + "\n- 既定値あり（自由入力で指定）";
        require(TextQuestionSupport.parse(operations) != null,
                "Japanese instructions ending with 教えてください must be actionable");
        require(TextQuestionSupport.parse(upload) != null, "The subsequent question must stay actionable");
        require(TextQuestionSupport.parseAll(operations + "\n\n" + upload).size() == 2,
                "Multiple question blocks in one message must yield separate replies");
        require(TextQuestionSupport.parseAll("Release changes:\n- first\n- second").isEmpty(),
                "Non-question bullet lists must not become answer buttons");
        require(TextQuestionSupport.parseAll("Which?\n- A\n- B\nTrailing unrelated prose").isEmpty(),
                "Partially malformed groups must not be silently ignored");
        String contextual = TextQuestionSupport.contextualAnswer(TextQuestionSupport.parse(operations), "単一 JVM で稼働");
        require(contextual.contains("hive の運用構成を教えてください") && contextual.contains("単一 JVM で稼働"),
                "Replies must retain question context when several questions are pending");
        {
            StyledText multiText = new StyledText();
            ChatTranscriptRenderer multi = new ChatTranscriptRenderer(multiText, null, null);
            List<String> routed = new ArrayList<>();
            multi.setQuestionReplyHandler(request -> routed.add(request.questions().get(0).question()));
            multi.appendUser("Design both configurations");
            multi.beginActivity(2_000L, TurnActivityTracker.Snapshot.empty());
            multi.appendAssistant(operations);
            multi.appendStreaming(Role.ASSISTANT, "Codex", upload);
            multi.finishStreaming();
            require(countOf(multiText.getText(), "[view.question.reply]") == 2,
                    "Separate consecutive agent questions must BOTH show answer actions");
            invokeTextActionOccurrence(multi, multiText, "[view.question.reply]", 0);
            invokeTextActionOccurrence(multi, multiText, "[view.question.reply]", 1);
            require(routed.size() == 2 && routed.get(0).contains("運用構成")
                            && routed.get(1).contains("最大ファイル容量"),
                    "Every answer action must retain its own question rather than the latest one");
            multi.appendUser("単一 JVM");
            invokeTextActionOccurrence(multi, multiText, "[view.question.reply]", 0);
            require(routed.size() == 3 && routed.get(2).contains("運用構成"),
                    "Older question action must survive live footer movement and answer insertion");
            multi.clear();
            multi.appendAssistant(operations + "\n\n" + upload);
            require(multiText.getText().contains("[view.question.reply 1/2]")
                            && multiText.getText().contains("[view.question.reply 2/2]"),
                    "Multiple groups within a single model message need distinct indexed actions");
            invokeTextAction(multi, multiText, "[view.question.reply 1/2]");
            invokeTextAction(multi, multiText, "[view.question.reply 2/2]");
            require(routed.get(3).contains("運用構成") && routed.get(4).contains("最大ファイル容量"),
                    "Grouped question actions must dispatch the correct individual request");
            multi.close();
        }

        StyledText text = new StyledText();
        ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
        java.util.concurrent.atomic.AtomicInteger answered = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger loaded = new java.util.concurrent.atomic.AtomicInteger();
        renderer.setQuestionReplyHandler(request -> {
            require(request.questions().get(0).options().get(1).label().equals("client only"),
                    "Action must retain the original choice, not the live preview");
            answered.incrementAndGet();
        });
        renderer.setHistoryDetailsHandler(loaded::incrementAndGet);
        renderer.appendUser("Inspect client");
        renderer.beginActivity(114_000L, TurnActivityTracker.Snapshot.empty());
        renderer.appendAssistant(question);
        require(answered.get() == 0, "Rendering must not answer or send anything automatically");
        assertOrdered(text.getText(), "client + server", "[view.question.reply]", "Thinking...");
        invokeTextAction(renderer, text, "[view.question.reply]");
        require(answered.get() == 1, "Reply action must call its handler once");
        renderer.appendUser("client only");
        invokeTextAction(renderer, text, "[view.question.reply]");
        require(answered.get() == 2, "Reply target must survive footer relocation");
        renderer.setAwaitingInput(true);
        require(text.getText().contains("requestInput.awaiting"), "Blocking request should show waiting state");
        renderer.setAwaitingInput(false);
        require(text.getText().contains("Thinking..."), "Completing the request restores live state");
        renderer.clear();
        ArrayList<Message> messages = new ArrayList<>();
        for (int i = 0; i < 50; i++) messages.add(new Message(Role.USER, "history " + i));
        renderer.render(messages);
        invokeTextAction(renderer, text, "[view.history.details]");
        require(loaded.get() == 1, "Omitted-history notice must expose a real action");
        // The notice names the newest request it hides so the history dialog can select it.
        ArrayList<String> omitted = new ArrayList<>();
        renderer.setHistoryTurnHandler(omitted::add);
        ArrayList<jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript> manyTurns = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            manyTurns.add(new jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript("turn-" + i,
                    List.of(new Message(Role.USER, "request " + i)), List.of(),
                    List.of(new Message(Role.ASSISTANT, "answer " + i))));
        }
        renderer.renderTurns(manyTurns, id -> -1L);
        invokeTextAction(renderer, text, "[view.history.details]");
        require(omitted.equals(List.of("turn-3")), "Notice must pass the last omitted request: " + omitted);
        renderer.renderTurns(manyTurns.subList(0, 3), id -> -1L);
        require(!text.getText().contains("view.history.omitted"), "Short history has no notice");
        renderer.setHistoryDetailsHandler(loaded::incrementAndGet);
        renderer.beginActivity(1L, TurnActivityTracker.Snapshot.empty());
        for (int i = 0; i < 35; i++) renderer.appendUser("item " + i + "x".repeat(900));
        invokeTextAction(renderer, text, "[view.history.details]");
        require(loaded.get() == 2, "History action hit range must survive repeated live trimming");
        renderer.close();
    }

    private static void invokeTextAction(ChatTranscriptRenderer renderer, StyledText text, String label) {
        invokeTextActionOccurrence(renderer, text, label, 0);
    }

    private static void invokeTextActionOccurrence(ChatTranscriptRenderer renderer, StyledText text,
            String label, int occurrence) {
        int start = -1;
        for (int i = 0; i <= occurrence; i++) start = text.getText().indexOf(label, start + 1);
        require(start >= 0, "Missing action " + label);
        try {
            var method = ChatTranscriptRenderer.class.getDeclaredMethod("textActionAt", int.class);
            method.setAccessible(true);
            Object action = method.invoke(renderer, start + 1);
            require(action != null, "Action is painted but not clickable: " + label);
            var field = action.getClass().getDeclaredField("run");
            field.setAccessible(true);
            ((Runnable) field.get(action)).run();
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static void verifyInterleavedHistory() {
        var items = List.of(
                java.util.Map.of("type", "userMessage", "content", List.of(java.util.Map.of("type", "text", "text", "Original task"))),
                java.util.Map.of("type", "agentMessage", "text", "Which scope?\n- Whole server\n- Client"),
                java.util.Map.of("type", "userMessage", "content", List.of(java.util.Map.of("type", "text", "text", "Only the client"))),
                java.util.Map.of("type", "agentMessage", "text", "Investigating the chosen scope"));
        var snapshot = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot("t", "", "", "", "",
                List.of(java.util.Map.of("id", "turn", "items", items)), java.util.Map.of());
        var turns = jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.turns(snapshot);
        require(turns.get(0).conversationMessages().get(1).text().startsWith("Which scope?"),
                "The formatter must not group all user messages before answers");
        StyledText text = new StyledText();
        ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null);
        renderer.renderTurnsWithActiveTurn(turns, id -> 311_000L, "turn", "Original task");
        assertOrdered(text.getText(), "Original task", "Which scope?", "Only the client",
                "Investigating the chosen scope", "Thinking...");
        require(countOf(text.getText(), "Thinking...") == 1, "Reopen must render only one live footer");
        renderer.close();
    }

    private static void verifyChangedFileActions() {
        var first = java.util.Map.of("id", "edit-1", "type", "fileChange", "status", "completed", "changes", List.of(
                java.util.Map.of("path", "/project/src/Same.java", "kind", java.util.Map.of("type", "update")),
                java.util.Map.of("path", "/project/src/New.java", "kind", "add"),
                java.util.Map.of("path", "/project/src/Old.java", "kind", "delete")));
        var second = java.util.Map.of("id", "edit-2", "type", "fileChange", "status", "completed", "changes", List.of(
                java.util.Map.of("path", "/project/src/Same.java", "kind", "update")));
        var items = List.of(java.util.Map.of("type", "userMessage", "content", List.of(java.util.Map.of("type", "text", "text", "EDIT_REQUEST"))),
                first, java.util.Map.of("type", "agentMessage", "text", "FIRST_EDIT_DONE"), second,
                java.util.Map.of("type", "agentMessage", "text", "SECOND_EDIT_DONE"));
        var snapshot = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot("thread", "", "", "", "",
                List.of(java.util.Map.of("id", "turn", "items", items)), java.util.Map.of());
        var turns = jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.turns(snapshot);
        require(turns.get(0).conversationMessages().get(3).fileChange().itemId().equals(jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID),
                "Saved request has a single file summary after all response messages");
        StyledText text = new StyledText();
        List<String> clicked = new ArrayList<>();
        int[] providerRows = {0};
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null)) {
            renderer.setChangedFileActions((turn, change) -> {
                providerRows[0] = change.files().size();
                return change.files().stream().map(file -> new ChatTranscriptRenderer.ChangedFileAction(
                        file.marker(), file.path().replace("/project/", ""), file.path(),
                        () -> clicked.add("compare:" + turn + ":" + change.itemId()),
                        () -> clicked.add("reveal:" + turn + ":" + change.itemId()))).toList();
            }, () -> clicked.add("all"));
            renderer.renderTurns(turns, id -> 0L);
            assertOrdered(text.getText(), "EDIT_REQUEST", "FIRST_EDIT_DONE", "SECOND_EDIT_DONE", "M src/Same.java");
            require(countOf(text.getText(), "M src/Same.java") == 1, "Repeated edits in one request have one file link");
            require(text.getText().contains("A src/New.java") && text.getText().contains("D src/Old.java"),
                    "Each request summary exposes A/D/M");
            require(!text.getText().contains("/project/"), "Absolute paths must not leak into the link labels");
            invokeTextActionOccurrence(renderer, text, "src/Same.java", 0);
            invokeTextActionOccurrence(renderer, text, "[view.changes.reveal]", 0);
            require(clicked.equals(List.of("compare:turn:__codex_turn_changes__", "reveal:turn:__codex_turn_changes__")),
                    "Compare belongs to the whole request; Explorer is independent");
            invokeTextActionOccurrence(renderer, text, "[view.changes.diff]", 0);
            require(clicked.get(clicked.size() - 1).equals("compare:turn:__codex_turn_changes__"),
                    "Explicit diff link opens this request's comparison for the file");
            invokeTextActionOccurrence(renderer, text, "[view.changes.turnDiff]", 0);
            require(clicked.get(clicked.size() - 1).equals("all"),
                    "Every request block links to its own change list, not only truncated ones");
            renderer.appendFileChanges("turn", turns.get(0).conversationMessages().get(3).fileChange());
            require(countOf(text.getText(), "M src/Same.java") == 1, "Replayed completion must not duplicate history links");
            renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
            renderer.appendFileChanges("next-turn", new jp.updateit.editroom.mcchappy.core.FileChangeRecord("edit-3", List.of(
                    new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("/project/src/Latest.java", "update"))));
            assertOrdered(text.getText(), "M src/Latest.java", "Thinking...");
            invokeTextActionOccurrence(renderer, text, "src/Same.java", 0);
            require(clicked.get(clicked.size() - 1).equals("compare:turn:__codex_turn_changes__"), "Live footer moves cannot corrupt older click positions");
            renderer.clear();
            var many = new ArrayList<jp.updateit.editroom.mcchappy.core.FileChangeRecord.File>();
            for (int i = 0; i < 125; i++) many.add(new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("/project/src/F" + i + ".java", "update"));
            renderer.appendFileChanges("bulk", new jp.updateit.editroom.mcchappy.core.FileChangeRecord("bulk-edit", many));
            require(providerRows[0] == 20 && countOf(text.getText(), "[view.changes.reveal]") == 20,
                    "Compact conversation bounds resource lookups and rendered rows, not stored file history");
            invokeTextActionOccurrence(renderer, text, "[view.changes.all]", 0);
            require(clicked.get(clicked.size() - 1).equals("all"), "Bulk operation exposes complete history index");
            String[] owner = {"original-thread"};
            renderer.setTurnChangesProvider((turn, files) -> new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                    jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, many), (turn, files) -> {
                String captured = owner[0]; return () -> clicked.add("all:" + captured + ":" + turn);
            });
            var noFileSnapshot = new jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot("thread", "", "", "", "",
                    List.of(java.util.Map.of("id", "diff-only-turn", "items", List.of(
                            java.util.Map.of("type", "userMessage", "content", List.of(java.util.Map.of("type", "text", "text", "DIFF_REQUEST"))),
                            java.util.Map.of("type", "agentMessage", "text", "DIFF_RESPONSE")))), java.util.Map.of());
            var noFileTurns = jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.turns(noFileSnapshot);
            renderer.renderTurns(noFileTurns, id -> 0L);
            assertOrdered(text.getText(), "DIFF_REQUEST", "DIFF_RESPONSE", "M src/F0.java");
            owner[0] = "other-thread";
            invokeTextActionOccurrence(renderer, text, "[view.changes.all]", 0);
            require(clicked.get(clicked.size() - 1).equals("all:original-thread:diff-only-turn"),
                    "all-files callback captures the originating thread at render time");
            renderer.renderTurnsWithActiveTurn(noFileTurns, id -> 0L, "diff-only-turn", "DIFF_REQUEST");
            require(!text.getText().contains("M src/F0.java"), "running request must not freeze a partial result block");
            renderer.finishStreaming();
            renderer.appendFileChanges("diff-only-turn", new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                    jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, many));
            require(countOf(text.getText(), "M src/F0.java") == 1, "completed diff-only request has exactly one result block");
        }
        System.out.println("REQUEST FILE LINK CHRONOLOGY, ACTION IDENTITY, REPLAY AND BOUNDED RENDERING PASSED");
    }

    private static void verifyUnifiedChangedFiles() {
        StyledText text = new StyledText();
        List<String> clicked = new ArrayList<>();
        String answer = "Done.\n\n**Changed Files**\n\n- `src/B.java`: added\n"
                + "- [src/A.java](/project/src/A.java)\n\nVerification: PASS";
        String summary = jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID;
        var a = new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("/project/src/A.java", "update");
        var b = new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("/project/src/B.java", "add");
        var files = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(summary, List.of(a, b));
        var empty = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(summary, List.of());
        try (var renderer = new ChatTranscriptRenderer(text, null, null)) {
            renderer.setChangedFileActions((turn, changes) -> changes.files().stream().map(file ->
                    new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path().replace("/project/", ""),
                            file.path(), () -> clicked.add("compare:" + turn + ":" + file.path()),
                            () -> clicked.add("reveal:" + turn + ":" + file.path()),
                            java.nio.file.Path.of(file.path()).toAbsolutePath(),
                            java.nio.file.Path.of("/project").toAbsolutePath())).toList(),
                    () -> clicked.add("all"));
            renderer.appendUser("Task");
            renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
            renderer.appendStreaming(Role.ASSISTANT, "Codex", answer);
            renderer.finishStreaming();
            renderer.completeActivity(1500L, TurnActivityTracker.Snapshot.empty());
            renderer.appendFileChanges("live", files);
            String visible = text.getText();
            require(countOf(visible, "A.java") == 1 && countOf(visible, "B.java") == 1
                    && !visible.contains("src/")
                    && !visible.contains("view.changes.historyTitle"), "Expected one file list: " + visible);
            assertOrdered(visible, "Changed Files", "[view.web.copyCode]", "[view.changes.turnDiff]",
                    "B.java: added", "[view.changes.diff]", "A.java", "[view.changes.diff]", "Verification: PASS");
            invokeTextActionOccurrence(renderer, text, "[view.changes.diff]", 0);
            invokeTextActionOccurrence(renderer, text, "[view.changes.reveal]", 1);
            invokeTextAction(renderer, text, "[view.changes.turnDiff]");
            require(clicked.equals(List.of("compare:live:/project/src/B.java", "reveal:live:/project/src/A.java", "all")),
                    "Actions must follow file identity, not output order: " + clicked);
            require(answer.equals(renderer.messageTextAt(visible.indexOf("B.java"))), "Copy keeps original Markdown");
            require(renderer.displayPage(0, 25).rows().stream().noneMatch(row -> row.role().equals("changes")),
                    "No duplicate WebView card");
            renderer.appendFileChanges("live", files);
            require(visible.equals(text.getText()), "Idempotent replay");
            renderer.setChangedFilePath("ABSOLUTE");
            assertOrdered(text.getText(), java.nio.file.Path.of(b.path()).toAbsolutePath() + ": added",
                    java.nio.file.Path.of(a.path()).toAbsolutePath().toString(), "Verification: PASS");
            require(answer.equals(renderer.messageTextAt(text.getText().indexOf("B.java"))),
                    "changing paths preserves Markdown");
            invokeTextActionOccurrence(renderer, text, "[view.changes.diff]", 0);
            invokeTextActionOccurrence(renderer, text, "[view.changes.reveal]", 1);
            require(clicked.subList(3, 5).equals(List.of("compare:live:/project/src/B.java", "reveal:live:/project/src/A.java")),
                    "changing paths leaves the same actions attached to reordered rows");
            renderer.setChangedFilePath("unknown");
            require(visible.equals(text.getText()), "unknown mode must safely restore compact labels");
            renderer.clear();
            renderer.appendUser("Task");
            renderer.appendAssistant(answer);
            renderer.appendFileChanges("late", empty);
            renderer.appendUser("Next");
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "Streaming");
            renderer.appendFileChanges("late", files);
            require(countOf(text.getText(), "A.java") == 1 && !text.getText().contains("src/A.java"),
                    "Late metadata shortens its own answer");
            invokeTextActionOccurrence(renderer, text, "[view.changes.diff]", 1);
            require(clicked.getLast().equals("compare:late:/project/src/A.java"), "Late comparison identity");
            renderer.appendFileChanges("late", new jp.updateit.editroom.mcchappy.core.FileChangeRecord(summary, List.of(a)));
            renderer.appendStreaming(Role.ASSISTANT, "Codex", " tail");
            renderer.finishStreaming();
            assertOrdered(text.getText(), "Changed Files", "Verification: PASS", "view.changes.compactTitle", "Next", "Streaming tail");
            require(countOf(text.getText(), "[view.changes.diff]") == 1
                    && text.getText().contains("src/A.java") && text.getText().contains("src/B.java"),
                    "Stale inline actions are removed and the unverified original paths are restored");
            for (String other : List.of("~~~\n" + answer + "\n~~~", "Changed Files\n- A.java\n- src/B.java",
                    "Changed Files\n- src/A.java\n- other/B.java", "Other Files\n- src/A.java\n- src/B.java",
                    "Changed Files\n- [src/A.java](/elsewhere/A.java)\n- src/B.java",
                    "Changed Files\n- src/A.java\n- src/B.java\n- other/C.java", answer + "\n" + answer,
                    "`Changed Files`\n- src/A.java\n- src/B.java")) {
                renderer.clear();
                renderer.appendUser("Task");
                renderer.appendAssistant(other);
                renderer.appendFileChanges("different", files);
                require(text.getText().contains("view.changes.compactTitle")
                        && !text.getText().contains("view.changes.historyTitle"),
                        "Unverified list keeps a distinct compact projection, not a second card: " + other);
                int compact = text.getText().indexOf("view.changes.compactTitle");
                require(text.getText().indexOf("[view.changes.diff]") > compact,
                        "No callbacks attached to an unverified model row");
            }
        }
        System.out.println("SAME-TURN CHANGED FILES, INLINE ACTIONS, RAW COPY AND LATE BACKFILL PASSED");
    }

    private static void verifyShortFileLabels() {
        var fixture = List.of(
                List.of("Backend", "private/very/deep/app/Handler.java"),
                List.of("Backend", "fixtures/app/Handler.java"),
                List.of("Backend", "Handler.java"),
                List.of("Frontend", "src/web/Handler.java"),
                List.of("", "outside/dir/Other.java"),
                List.of("Backend", "private/very/deep/Helper.java"),
                List.of("Backend", "src/main/resources/login/messages.properties"),
                List.of("Backend", "src/main/resources/admin/messages.properties"),
                List.of("Frontend", "one/messages.properties"),
                List.of("", "outside/qa/Unowned.java"),
                List.of("", "external/test/Unowned.java"));
        var rows = fixture.stream().map(item -> {
            String project = item.getFirst(), path = item.getLast();
            var root = java.nio.file.Path.of("/test").toAbsolutePath();
            var action = new ChatTranscriptRenderer.ChangedFileAction("M", path, "/test/" + path, () -> { },
                    () -> { }, root.resolve(path), root,
                    project.isBlank() ? null : new ChangedFilesList.ProjectPath(project, path));
            return new ChangedFilesList.Row(action, "");
        }).toList();
        var compact = PreferenceConstants.ChangedFilePath.DUPLICATES;
        var shortRows = ChangedFilesList.captions(rows, compact);
        require(shortRows.stream().map(ChangedFilesList.Row::caption).toList().equals(List.of(
                "Backend / private/very/deep/app/Handler.java", "Backend / fixtures/app/Handler.java", "Backend / Handler.java",
                "Frontend / Handler.java", "Other.java", "Backend / Helper.java",
                "Backend / src/main/resources/login/messages.properties",
                "Backend / src/main/resources/admin/messages.properties",
                "Frontend / messages.properties", "qa/Unowned.java", "test/Unowned.java")),
                "only project/name collisions use the full path from the Eclipse project root");
        require(shortRows.getFirst().action() == rows.getFirst().action(), "shortening does not replace a file reference");
        var relative = ChangedFilesList.captions(rows, PreferenceConstants.ChangedFilePath.PROJECT_RELATIVE);
        require(relative.get(3).caption().equals("Frontend / src/web/Handler.java")
                && relative.get(4).caption().equals("Other.java")
                && relative.get(5).caption().equals("Backend / private/very/deep/Helper.java")
                && relative.get(9).caption().equals("qa/Unowned.java"),
                "relative mode uses the project root only when ownership is known");
        var absolute = ChangedFilesList.captions(rows, PreferenceConstants.ChangedFilePath.ABSOLUTE);
        for (int i = 0; i < rows.size(); i++) {
            var action = rows.get(i).action();
            require(absolute.get(i).caption().equals(action.resolved().toString())
                    && absolute.get(i).action() == action && relative.get(i).action() == action,
                    "absolute mode retains the physical path and action identity");
        }
        var unknown = new ChatTranscriptRenderer.ChangedFileAction("M", "invalid", "invalid", () -> { }, () -> { });
        require(ChangedFilesList.captions(List.of(new ChangedFilesList.Row(unknown, "")),
                PreferenceConstants.ChangedFilePath.ABSOLUTE).getFirst().caption().equals("invalid"),
                "do not turn an unresolved label into an absolute path");
        var guessed = java.nio.file.Path.of("/fixture/ide/src/Unknown.txt").toAbsolutePath();
        var legacy = new ChatTranscriptRenderer.ChangedFileAction("M", "src/Unknown.txt", "Compare",
                () -> { }, () -> { }, guessed, null, null, false);
        var fallback = ChangedFilesList.captions(List.of(new ChangedFilesList.Row(legacy, "")),
                PreferenceConstants.ChangedFilePath.ABSOLUTE).getFirst();
        require("Unknown.txt".equals(fallback.caption()) && fallback.action() == legacy,
                "a synthetic absolute target for a legacy reference is not a verified display path");
        var repeated = ChangedFilesList.captions(List.of(rows.getFirst(), rows.getFirst()), compact);
        require(repeated.stream().map(ChangedFilesList.Row::caption).toList().equals(List.of(
                "Backend / private/very/deep/app/Handler.java (1)",
                "Backend / private/very/deep/app/Handler.java (2)")), "identical labels retain ordinal fallback");
        System.out.println("PROJECT FILE LABELS, PROJECT-RELATIVE DUPLICATES AND OUTSIDE PROJECT PASSED");
    }

    private static void verifySummarizedChangedFiles() {
        String answer = "Summary: history-test-1.txt〜history-test-20.txtを追加\n\n"
                + "**Changed Files:**\n- A — 上記20ファイル（プロジェクト直下）\n\nVerification:\n- OK\n\nRisks:\nNone";
        var files = java.util.stream.IntStream.rangeClosed(1, 20)
                .mapToObj(i -> new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("history-test-" + i + ".txt", "add"))
                .toList();
        var change = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, files);
        StyledText text = new StyledText();
        var clicks = new ArrayList<String>();
        var cwd = java.nio.file.Path.of("/project");
        try (var renderer = new ChatTranscriptRenderer(text, null, null)) {
            renderer.setChangedFileActions((turn, changes) -> changes.files().stream().map(file ->
                    new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path(), file.path(),
                            () -> clicks.add("diff:" + turn + ":" + file.path()),
                            () -> clicks.add("reveal:" + turn + ":" + file.path()), cwd.resolve(file.path()), cwd))
                    .toList(), null);
            renderer.appendUser("Task");
            renderer.appendAssistant(answer);
            renderer.appendFileChanges("summary", change);
            String visible = text.getText();
            assertOrdered(visible, "Summary:", "Changed Files", "上記20ファイル（プロジェクト直下）",
                    "A history-test-1.txt", "A history-test-20.txt", "Verification:", "Risks:");
            require(countOf(visible, "[view.changes.diff]") == 20 && countOf(visible, "[view.changes.reveal]") == 20
                    && !visible.contains("view.changes.historyTitle") && !visible.contains("view.changes.compactTitle"),
                    "20 tracked entries inside the answer section with no extra heading");
            require(answer.equals(renderer.messageTextAt(visible.indexOf("上記20ファイル"))), "Raw Markdown unchanged");
            require(renderer.displayPage(0, 25).rows().stream().noneMatch(r -> "changes".equals(r.role())),
                    "No standalone change card");
            invokeTextActionOccurrence(renderer, text, "[view.changes.diff]", 0);
            invokeTextActionOccurrence(renderer, text, "[view.changes.reveal]", 19);
            invokeTextAction(renderer, text, "[view.web.copyCode]");
            require(org.eclipse.swt.dnd.Clipboard.last.equals(
                            files.stream().map(file -> "A " + file.path()).collect(java.util.stream.Collectors.joining("\n"))),
                    "Copy code contains only the tracked status and paths");
            require(clicks.equals(List.of("diff:summary:history-test-1.txt", "reveal:summary:history-test-20.txt")),
                    "Tracked path and turn retained: " + clicks);
        }
        System.out.println("SAME-TURN 20-FILE SUMMARY WITHOUT SEPARATE CARD PASSED");
    }

    private static void verifyLateChangedFileSummary() {
        StyledText text = new StyledText();
        List<String> clicked = new ArrayList<>();
        var firstFile = new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("/project/src/First.java", "update");
        var lateFile = new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("/project/src/Late.java", "add");
        var first = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, List.of(firstFile));
        var complete = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(
                jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID, List.of(firstFile, lateFile));
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null)) {
            renderer.setChangedFileActions((turn, change) -> change.files().stream().map(file ->
                    new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path().replace("/project/", ""),
                            file.path(), () -> clicked.add("compare:" + turn + ":" + file.path()),
                            () -> clicked.add("reveal:" + turn + ":" + file.path()))).toList(), null);
            renderer.appendUser("FIRST_REQUEST");
            renderer.appendAssistant("FIRST_RESPONSE");
            renderer.appendFileChanges("first-turn", first);
            renderer.appendUser("NEXT_REQUEST");
            renderer.beginActivity(0L, TurnActivityTracker.Snapshot.empty());
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "NEXT_RESPONSE");
            renderer.appendFileChanges("first-turn", complete);
            renderer.appendStreaming(Role.ASSISTANT, "Codex", "_TAIL");
            renderer.finishStreaming();
            require(text.getText().contains("A src/Late.java"),
                    "Later history pages must refresh an already rendered request summary");
            require(text.getText().contains("NEXT_RESPONSE_TAIL"),
                    "Refreshing older file links must preserve the following message's live stream offsets");
            assertOrdered(text.getText(), "FIRST_RESPONSE", "M src/First.java", "A src/Late.java",
                    "NEXT_REQUEST", "NEXT_RESPONSE", "Thinking...");
            require(countOf(text.getText(), "M src/First.java") == 1,
                    "Refreshing a request must replace its result without duplicate file links");
            invokeTextAction(renderer, text, "src/Late.java");
            require(clicked.getLast().equals("compare:first-turn:/project/src/Late.java"),
                    "A backfilled file link must compare its originating request");
            renderer.appendUser("STEER_NEXT");
            invokeTextAction(renderer, text, "src/First.java");
            require(clicked.getLast().equals("compare:first-turn:/project/src/First.java"),
                    "Later footer movement must preserve refreshed summary action offsets");
            renderer.appendFileChanges("first-turn", complete);
            require(countOf(text.getText(), "A src/Late.java") == 1,
                    "Replaying an enriched request summary must stay idempotent");
        }
        System.out.println("LATE REQUEST SUMMARY REFRESH AND ORIGINAL ACTION OFFSETS PASSED");
    }


    private static void verifyEmptyAndEarlierTurnBackfill() {
        StyledText text = new StyledText();
        List<String> clicked = new ArrayList<>();
        String summary = jp.updateit.editroom.mcchappy.core.TurnFileChanges.SUMMARY_ID;
        var empty = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(summary, List.of());
        var first = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(summary, List.of(
                new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("first.txt", "add")));
        var earlierPartial = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(summary, List.of(
                new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("known.txt", "update")));
        var earlierFull = new jp.updateit.editroom.mcchappy.core.FileChangeRecord(summary, List.of(
                new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("known.txt", "update"),
                new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("late.txt", "add")));
        java.util.Map<String,jp.updateit.editroom.mcchappy.core.FileChangeRecord> saved = new java.util.HashMap<>();
        saved.put("empty-A", empty); saved.put("partial-B", earlierPartial);
        var userA = new Message(Role.USER,"REQUEST_A");
        var replyA = new Message(Role.ASSISTANT,"RESPONSE_A");
        var userB = new Message(Role.USER,"REQUEST_B");
        var replyB = new Message(Role.ASSISTANT,"RESPONSE_B");
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null)) {
            renderer.setChangedFileActions((turn, change) -> change.files().stream().map(file ->
                    new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path(), file.path(),
                            () -> clicked.add("compare:"+turn+":"+file.path()),
                            () -> clicked.add("reveal:"+turn+":"+file.path()))).toList(), null);
            renderer.setTurnChangesProvider((turn, fallback) -> saved.getOrDefault(turn, fallback), null);
            renderer.renderTurnsWithActiveTurn(List.of(
                    new TurnTranscript("empty-A",List.of(userA),List.of(),List.of(replyA)),
                    new TurnTranscript("partial-B",List.of(userB),List.of(),List.of(replyB))),
                    turn -> 1L,"live-C","REQUEST_C");
            require(!text.getText().contains("first.txt"),"an empty result reserves a position without displaying an empty header");
            renderer.appendStreaming(Role.ASSISTANT,"Codex","RESPONSE_C");
            saved.put("empty-A", first); saved.put("partial-B", earlierFull);
            renderer.refreshFileChangesForVisibleTurns();
            renderer.appendStreaming(Role.ASSISTANT,"Codex","_TAIL");
            renderer.finishStreaming();
            assertOrdered(text.getText(),"REQUEST_A","RESPONSE_A","A first.txt", "REQUEST_B","RESPONSE_B", "M known.txt","A late.txt", "REQUEST_C","RESPONSE_C_TAIL","Thinking...");
            require(countOf(text.getText(),"A first.txt")==1 && countOf(text.getText(),"A late.txt")==1,
                    "late history must keep one result block at each original request's end");
            invokeTextAction(renderer,text,"first.txt");
            require(clicked.getLast().equals("compare:empty-A:first.txt"),"an inserted result retains its original request identity");
            invokeTextAction(renderer,text,"late.txt");
            require(clicked.getLast().equals("compare:partial-B:late.txt"),"an earlier insertion must shift following result actions");
            renderer.appendUser("STEER_C");
            renderer.refreshFileChangesForVisibleTurns();
            invokeTextAction(renderer,text,"known.txt");
            require(clicked.getLast().equals("compare:partial-B:known.txt"),"footer movement must preserve backfilled actions");
            require(countOf(text.getText(),"A first.txt")==1,"duplicate backfill must remain idempotent");
            for (int index=0; index<20; index++) renderer.appendAssistant("WINDOW_"+index+"\n"+"filler\n".repeat(40));
            require(!text.getText().contains("REQUEST_A"),"fixture must trim the first request");
            renderer.refreshFileChangesForVisibleTurns();
            renderer.appendFileChanges("empty-A", first);
            require(!text.getText().contains("first.txt"),"a trimmed result slot must not reappear at a later request's end");
        }
        System.out.println("EMPTY RESULT BACKFILL / EARLIER TURN REFRESH / LIVE STREAM / ACTION OFFSETS / TRIM PASSED");
    }

    private static void assertOrdered(String text, String... markers) {
        int previous = -1;
        for (String marker : markers) {
            int index = text.indexOf(marker, previous + 1);
            require(index > previous, "Transcript order violation for " + marker + ": " + text);
            previous = index;
        }
    }

    private static int countOf(String value, String needle) {
        int count = 0;
        for (int pos = 0; (pos = value.indexOf(needle, pos)) >= 0; pos += needle.length()) {
            count++;
        }
        return count;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
