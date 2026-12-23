package jp.updateit.editroom.mcchappy.core;

/** Adds/removes the model-side routing directive used with context-mode MCP. */
public final class ContextModeInstructions {
    private static final String START = "<codex-eclipse-context-mode>";
    private static final String END = "</codex-eclipse-context-mode>";
    private static final String DIRECTIVE = """
            context-mode is enabled for this EDITROOM-mc-chappy session.
            Route operations that can emit substantial raw output through the context-mode MCP tools.
            Prefer ctx_execute, ctx_batch_execute, ctx_search, ctx_index, and ctx_fetch_and_index instead of dumping
            large shell, file, search, or web results directly into the conversation. Return only the concise result
            needed for the task. Use normal tools directly only when their output is predictably small.
            """.strip();

    private static final String SUFFIX = augment("");

    private ContextModeInstructions() {
    }

    public static String augment(String message) {
        String safe = message == null ? "" : message;
        if (safe.contains(START)) {
            return safe;
        }
        return safe + "\n\n" + START + "\n" + DIRECTIVE + "\n" + END;
    }

    /** Keep literal markers, including unclosed tags in a user's code sample. */
    static String stripGeneratedSuffix(String message) {
        return message.endsWith(SUFFIX) ? message.substring(0, message.length() - SUFFIX.length()) : message;
    }

    public static String strip(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        int start = message.indexOf(START);
        if (start < 0) {
            return message;
        }
        int end = message.indexOf(END, start + START.length());
        if (end < 0) {
            return message.substring(0, start).stripTrailing();
        }
        String before = message.substring(0, start).stripTrailing();
        String after = message.substring(end + END.length()).stripLeading();
        if (before.isEmpty()) {
            return after;
        }
        if (after.isEmpty()) {
            return before;
        }
        return before + "\n\n" + after;
    }
}
