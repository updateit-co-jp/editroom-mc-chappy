package jp.updateit.editroom.mcchappy.ui;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Summarizes Codex's Rust tracing stderr for the one-line UI status.
 * The transport layer still retains its original bounded stderr tail.
 */
final class CodexStderrSummary {
    private static final int MAX_VISIBLE_CHARS = 160;
    private static final Pattern CSI = Pattern.compile("\u001B\\[[0-?]*[ -/]*[@-~]");
    private static final Pattern OSC = Pattern.compile("\u001B\\].*?(?:\u0007|\u001B\\\\)");
    private static final Pattern TIMESTAMP = Pattern.compile(
            "^(?:\\[)?\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?"
                    + "(?:Z|[+-]\\d{2}:?\\d{2})?(?:\\])?\\s+");
    private static final Pattern SEVERITY = Pattern.compile("^(ERROR|WARN|WARNING|INFO|DEBUG|TRACE)\\b\\s*:?\\s*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LOGGER_PREFIX = Pattern.compile(
            "^(?:[A-Za-z_][\\w.-]*(?:::[\\w.-]+)+|[A-Za-z_][\\w.-]*(?:\\.[\\w.-]+)+)\\s*:\\s*");
    private static final Pattern ERROR_START = Pattern.compile(
            "^(?:error|fatal|panic|exception|failed)\\s*[:\\[]", Pattern.CASE_INSENSITIVE);

    private CodexStderrSummary() {
    }

    /** Returns null for routine tracing that must not overwrite the UI status. */
    static String summarize(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        String cleaned = OSC.matcher(line).replaceAll("");
        cleaned = CSI.matcher(cleaned).replaceAll("");
        // Defensive removal of other terminal controls, including stray ESC.
        cleaned = cleaned.replaceAll("[\\p{Cc}&&[^\\t]]", " ").trim().replaceAll("\\s+", " ");
        cleaned = TIMESTAMP.matcher(cleaned).replaceFirst("").trim();

        Matcher severity = SEVERITY.matcher(cleaned);
        if (severity.find()) {
            String level = severity.group(1).toUpperCase(Locale.ROOT);
            if (!"ERROR".equals(level) && !"WARN".equals(level) && !"WARNING".equals(level)) {
                return null;
            }
            String message = stripLoggerPrefix(cleaned.substring(severity.end()).trim());
            return bounded("Codex " + ("ERROR".equals(level) ? "error" : "warning") + ": " + message);
        }
        if (cleaned.startsWith("[stderr line omitted:")) {
            return "Codex error: diagnostic log line exceeded the safety limit";
        }
        if (!ERROR_START.matcher(cleaned).find()) {
            return null;
        }
        return bounded("Codex error: " + cleaned);
    }

    private static String stripLoggerPrefix(String message) {
        String result = LOGGER_PREFIX.matcher(message).replaceFirst("").trim();
        return result.isBlank() ? "No error detail supplied" : result;
    }

    private static String bounded(String text) {
        return text.length() <= MAX_VISIBLE_CHARS
                ? text
                : text.substring(0, MAX_VISIBLE_CHARS - 1) + "…";
    }
}
