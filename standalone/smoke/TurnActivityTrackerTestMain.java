package jp.updateit.editroom.mcchappy.ui;

import java.util.function.Function;

public final class TurnActivityTrackerTestMain {
    private TurnActivityTrackerTestMain() {
    }

    public static void main(String[] args) {
        TurnActivityTracker tracker = new TurnActivityTracker();
        TurnActivityTracker working = new TurnActivityTracker();
        working.ensureWorkingPlaceholder("Thinking", "Working…");
        require(working.snapshot().sections().size() == 1,
                "An otherwise silent turn must expose one bounded working placeholder");
        require(working.snapshot().sections().get(0).summary().contains("Working"),
                "The placeholder must explain that Codex is still active");
        var waiting = working.snapshot();
        for (String empty : new String[] { null, "", " ", "\n", "[]", "{}", "()", "null" }) {
            working.append("stream", "Thinking", empty);
            working.event("Tool", empty);
            require(working.snapshot().equals(waiting),
                    "A non-displayable fragment must not evict or invalidate the working row");
        }
        working.event("Tool", "Inspecting source files");
        require(working.snapshot().sections().size() == 1,
                "The first real activity must replace, not accumulate beside, the placeholder");
        require(working.snapshot().sections().get(0).summary().contains("Inspecting source files"),
                "Real activity must replace the synthetic working row");
        var spaced = new TurnActivityTracker();
        spaced.ensureWorkingPlaceholder("Thinking", "Working…");
        spaced.append("a", "Tool", "Checking");
        spaced.append("a", "Tool", " ");
        spaced.append("a", "Tool", "files");
        require(spaced.snapshot().sections().size() == 1 && spaced.detail("a").equals("Checking files"),
                "Whitespace inside a real operation must be retained");
        spaced.clear();
        spaced.ensureWorkingPlaceholder("Thinking", "Working…");
        spaced.append("a", "Tool", " ");
        require(spaced.snapshot().sections().getFirst().summary().equals("Working…"),
                "Starting another turn must not reuse the old operation");
        var full = new TurnActivityTracker();
        for (int i = 0; i < 256; i++) full.complete("op-" + i, "Tool", "Result " + i);
        var before = full.snapshot();
        full.append("new", "Tool", " ");
        full.event("Tool", "[]");
        require(full.snapshot().equals(before), "An empty update must not evict the oldest visible row");

        TurnActivityTracker empty = new TurnActivityTracker();
        empty.begin("empty-reasoning", "Thinking", "[]");
        require(empty.snapshot().sections().isEmpty(),
                "Structural empty arrays must not become visible Thinking rows");
        empty.replaceWithSummary("context", "Context-mode",
                "2 context-mode calls. Latest: ctx_search (completed)",
                "### 1. ctx_search — completed\nResult: first\n\n### 2. ctx_search — completed\nResult: second");
        TurnActivityTracker.SectionSummary context = empty.snapshot().sections().get(0);
        require(context.summary().startsWith("2 context-mode calls"),
                "Context-mode must expose an explicit one-line summary");
        require(empty.detail("context").contains("Result: second"),
                "Context-mode expansion must expose detail content distinct from the summary");

        TurnActivityTracker streamed = new TurnActivityTracker();
        streamed.begin("streamed", "Thinking", "");
        streamed.append("streamed", "Thinking", "Investigated the app-server notification path");
        streamed.complete("streamed", "Thinking", "");
        require(streamed.snapshot().sections().size() == 1,
                "A blank completion must preserve the streamed one-line summary");
        require(streamed.snapshot().sections().get(0).summary().contains("notification path"),
                "A streamed reasoning summary must not collapse to an empty row");

        TurnActivityTracker history = new TurnActivityTracker();
        for (int index = 0; index < 40; index++) {
            history.complete("operation-" + index, "Thinking", "Operation " + index + " completed");
        }
        require(history.snapshot().sections().size() == 40,
                "Summary history must outlive the smaller retained-detail window");
        require(history.detail("operation-0").isEmpty(),
                "Old detail bodies must be released while their one-line summaries remain");
        require(!history.snapshot().sections().get(0).summary().isBlank(),
                "Released details must retain a frozen one-line summary");

        tracker.begin("reasoning", "Thinking", "Inspecting");
        tracker.append("reasoning", "Thinking", " files");
        tracker.event("MCP", "context-mode completed");
        TurnActivityTracker.Snapshot snapshot = tracker.snapshot();
        require(snapshot.sections().size() == 2, "Snapshot must expose one compact row per operation");
        require(snapshot.sections().get(0).summary().contains("Inspecting files"),
                "Operation rows must retain a readable summary");
        require(tracker.detail("reasoning").contains("Inspecting files"),
                "Detail text must be fetched independently when a row is expanded");
        String details = tracker.details();
        require(details.contains("**Thinking**\nInspecting files"), "Streaming section must be merged");
        require(details.contains("**MCP**\ncontext-mode completed"), "Tool event must be retained");
        tracker.replace("reasoning", "Thinking", "Inspection complete");
        require(tracker.details().contains("Inspection complete"), "Completed item must replace partial content");
        tracker.complete("reasoning", "Thinking", "Inspection complete");
        require(tracker.snapshot().sections().get(0).completed(),
                "Completed operations must be identifiable without rendering their details");
        tracker.append("reasoning", "Thinking", "x".repeat(200_000));
        String bounded = tracker.details();
        require(bounded.length() < 130_000, "Large activity output must remain bounded");
        require(bounded.contains("characters omitted"), "Bounded activity must explain omitted output");
        require(tracker.snapshot().sections().get(0).summary().length() <= 180,
                "Frequent UI snapshots must remain summary-sized");
        Function<String, String> archivedDetails = tracker.detailProviderSnapshot();
        tracker.clear();
        require(tracker.isEmpty(), "Clear must remove all activity");
        require(archivedDetails.apply("reasoning").contains("characters omitted"),
                "Completed activity details must remain lazy-expandable after the next turn starts");
        System.out.println("TURN ACTIVITY TRACKER TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
