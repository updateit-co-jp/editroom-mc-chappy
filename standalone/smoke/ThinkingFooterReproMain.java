package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.swt.custom.StyledText;

/** Minimal reproduction using the production renderer, before and after the fix. */
public final class ThinkingFooterReproMain {
    private ThinkingFooterReproMain() { }
    public static void main(String[] args) {
        boolean oldExpected = args.length == 1 && "--expect-old-order".equals(args[0]);
        StyledText text = new StyledText();
        try (ChatTranscriptRenderer renderer = new ChatTranscriptRenderer(text, null, null)) {
            renderer.appendUser("ORIGINAL_TASK");
            renderer.beginActivity(114_000L, TurnActivityTracker.Snapshot.empty());
            renderer.appendAssistant("Which scope?\n- Server\n- Client");
            renderer.appendUser("SELECTED_CLIENT_ONLY");
            int thinking = text.getText().indexOf("Thinking...");
            int reply = text.getText().indexOf("SELECTED_CLIENT_ONLY");
            boolean oldOrder = thinking >= 0 && thinking < reply;
            if (oldOrder != oldExpected || thinking < 0 || reply < 0) {
                throw new AssertionError("Unexpected Thinking position: thinking=" + thinking + " reply=" + reply);
            }
            System.out.println((oldExpected ? "OLD ORDER BUG REPRODUCED" : "LIVE FOOTER ORDER FIX VERIFIED")
                    + " (thinking=" + thinking + ", reply=" + reply + ")");
        }
    }
}
