package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Lightweight projection of thread/list for history navigation. */
public record ThreadHistoryPage(List<Entry> entries, String nextCursor) {
    private static final int TITLE_LIMIT = 160;

    public ThreadHistoryPage {
        entries = entries == null || entries.isEmpty()
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public record Entry(
            String id,
            String title,
            long timestamp,
            String model,
            String reasoningEffort) {
        public Entry {
            id = id == null ? "" : id;
            title = title == null || title.isBlank() ? id
                    : compactTitle(ProjectScope.stripInstructions(
                            ContextModeInstructions.strip(AgentsMdSupport.stripPreview(title))), TITLE_LIMIT);
            if (title.isBlank()) {
                title = id;
            }
            model = normalize(model);
            reasoningEffort = normalize(reasoningEffort);
        }

        public Entry(String id, String title, long timestamp) {
            this(id, title, timestamp, null, null);
        }
    }

    public static ThreadHistoryPage fromMap(Map<String, Object> map) {
        ArrayList<Entry> entries = new ArrayList<>();
        for (Object value : JsonValues.array(map.get("data"))) {
            Map<String, Object> thread = JsonValues.object(value);
            String id = JsonValues.string(thread.get("id"));
            if (id == null || id.isBlank()) {
                continue;
            }
            String titleSource = firstNonBlank(
                    JsonValues.string(thread.get("name")),
                    JsonValues.string(thread.get("preview")),
                    id);
            long timestamp = JsonValues.longValueOrDefault(thread.get("recencyAt"), 0L);
            if (timestamp == 0L) {
                timestamp = JsonValues.longValueOrDefault(thread.get("updatedAt"), 0L);
            }
            if (timestamp == 0L) {
                timestamp = JsonValues.longValueOrDefault(thread.get("createdAt"), 0L);
            }
            entries.add(new Entry(
                    id,
                    titleSource,
                    timestamp,
                    firstNonBlank(
                            JsonValues.string(thread.get("model")),
                            JsonValues.string(thread.get("modelId")),
                            JsonValues.string(thread.get("model_id"))),
                    firstNonBlank(
                            JsonValues.string(thread.get("reasoningEffort")),
                            JsonValues.string(thread.get("reasoning_effort")))));
        }
        return new ThreadHistoryPage(entries, JsonValues.string(map.get("nextCursor")));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (hasNonWhitespace(value)) {
                return value;
            }
        }
        return "";
    }

    private static boolean hasNonWhitespace(String value) {
        if (value == null) {
            return false;
        }
        for (int index = 0; index < value.length();) {
            int codePoint = value.codePointAt(index);
            if (!Character.isWhitespace(codePoint)) {
                return true;
            }
            index += Character.charCount(codePoint);
        }
        return false;
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    static String compactTitle(String value, int maximumCodePoints) {
        if (value == null || maximumCodePoints < 1) {
            return "";
        }
        StringBuilder result = new StringBuilder(Math.min(value.length(), maximumCodePoints));
        boolean pendingSpace = false;
        int written = 0;
        boolean truncated = false;
        for (int index = 0; index < value.length();) {
            int codePoint = value.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) {
                pendingSpace = result.length() > 0;
                continue;
            }
            int required = 1 + (pendingSpace && result.length() > 0 ? 1 : 0);
            if (written + required > maximumCodePoints) {
                truncated = true;
                break;
            }
            if (pendingSpace && result.length() > 0) {
                result.append(' ');
                written++;
            }
            pendingSpace = false;
            result.appendCodePoint(codePoint);
            written++;
        }
        if (truncated) {
            if (written >= maximumCodePoints && result.length() > 0) {
                int lastCodePoint = result.codePointBefore(result.length());
                result.setLength(result.length() - Character.charCount(lastCodePoint));
            }
            result.append('…');
        }
        return result.toString();
    }
}
