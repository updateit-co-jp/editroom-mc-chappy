package jp.updateit.editroom.mcchappy.ui;

public final class CodexStderrSummaryTestMain {
    private CodexStderrSummaryTestMain() { }

    public static void main(String[] args) {
        assertSummary("\u001b[2m2026-10-13T00:56:20.605661Z\u001b[0m "
                + "\u001b[31mERROR\u001b[0m \u001b[2mcodex_core::transport:\u001b[0m connection failed",
                "Codex error: connection failed");
        assertSummary("2026-10-13T00:56:20Z WARN codex_core::session: retry in 3 seconds",
                "Codex warning: retry in 3 seconds");
        assertSummary("ERROR unable to open file: permission denied",
                "Codex error: unable to open file: permission denied");
        assertSummary("fatal: runtime unavailable", "Codex error: fatal: runtime unavailable");
        assertSummary("[stderr line omitted: line too long]",
                "Codex error: diagnostic log line exceeded the safety limit");
        assertSummary("2026-10-13T00:56:20Z INFO codex_core::runtime: started", null);
        assertSummary("2026-10-13T00:56:20Z DEBUG debug tracing", null);
        assertSummary("\u001b[2m2026-10-13T00:56:20Z\u001b[0m", null);
        assertSummary(null, null);
        String huge = "ERROR " + "X".repeat(10_000);
        String result = CodexStderrSummary.summarize(huge);
        if (result == null || result.length() > 160 || !result.endsWith("…")) {
            throw new AssertionError("Stderr summary must be bounded");
        }
        System.out.println("CODEX STDERR SUMMARY TEST PASSED");
    }

    private static void assertSummary(String input, String expected) {
        String actual = CodexStderrSummary.summarize(input);
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("Expected [" + expected + "] got [" + actual + "]");
        }
    }
}
