package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Unabridged, chronological page returned by the read-only history API. */
public record ThreadDetailsPage(List<Map<String, Object>> turns, String nextCursor, boolean itemPages) {
    public ThreadDetailsPage(List<Map<String, Object>> turns, String nextCursor) {
        this(turns, nextCursor, false);
    }
    public ThreadDetailsPage {
        turns = turns == null ? List.of() : List.copyOf(turns);
        nextCursor = nextCursor == null || nextCursor.isBlank() ? null : nextCursor;
    }

    static ThreadDetailsPage fromMap(Map<String, Object> result) {
        if (!(result.get("data") instanceof List<?>)) {
            throw new IllegalArgumentException("History response is missing its data array");
        }
        ArrayList<Map<String, Object>> turns = new ArrayList<>();
        for (Object raw : JsonValues.array(result.get("data"))) {
            Map<String, Object> turn = JsonValues.object(raw);
            String view = JsonValues.string(turn.get("itemsView"));
            if (turn.isEmpty() || !(turn.get("items") instanceof List<?>)
                    || (view != null && !"full".equals(view))) {
                throw new IllegalArgumentException("History API did not return full turn items");
            }
            turns.add(JsonValues.immutableObject(turn));
        }
        return new ThreadDetailsPage(turns, JsonValues.string(result.get("nextCursor")));
    }

    static ThreadDetailsPage fromItems(Map<String, Object> result) {
        if (!(result.get("data") instanceof List<?>)) {
            throw new IllegalArgumentException("History response is missing its data array");
        }
        LinkedHashMap<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Object raw : JsonValues.array(result.get("data"))) {
            Map<String, Object> entry = JsonValues.object(raw);
            String id = JsonValues.string(entry.get("turnId"));
            Map<String, Object> item = JsonValues.object(entry.get("item"));
            if (id == null || id.isBlank() || item.isEmpty()) {
                throw new IllegalArgumentException("History response contains an invalid item");
            }
            grouped.computeIfAbsent(id, ignored -> new ArrayList<>()).add(item);
        }
        ArrayList<Map<String, Object>> turns = new ArrayList<>();
        grouped.forEach((id, items) -> turns.add(Map.of("id", id, "items", List.copyOf(items))));
        return new ThreadDetailsPage(turns, JsonValues.string(result.get("nextCursor")), true);
    }

    /** Text is not passed through any live-view window/preview truncation. */
    public String text() {
        StringBuilder result = new StringBuilder();
        for (Map<String, Object> turn : turns) result.append(turnText(turn));
        return result.toString();
    }

    /** One request's unabridged text, the unit indexed by {@link ThreadHistoryArchive}. */
    public static String turnText(Map<String, Object> turn) {
        StringBuilder result = new StringBuilder(turnHeader(turn));
        for (Object raw : JsonValues.array(turn.get("items"))) result.append(itemText(JsonValues.object(raw)));
        return result.toString();
    }

    static String turnHeader(Map<String, Object> turn) {
        return "\n=== Turn " + JsonValues.string(turn.get("id")) + " ===\n";
    }

    /** One item's unabridged text, ending with a blank separator line. */
    static String itemText(Map<String, Object> item) {
        return formatItem(item).value();
    }

    // Remember the actual message body, not a guessed boundary in the resulting
    // string (an answer can itself contain "Codex:" or an attachment marker).
    record FormattedItem(String value, int bodyStart, int bodyEnd) { }

    static FormattedItem formatItem(Map<String, Object> item) {
        int bodyStart = -1;
        StringBuilder result = new StringBuilder();
        String type = JsonValues.string(item.get("type"));
        ThreadSnapshot snapshot = new ThreadSnapshot("", "", "", "", "",
                List.of(Map.of("items", List.of(item))), Map.of());
        // Preserve text verbatim; the compact formatter strips leading
        // indentation and whitespace, which is inappropriate for full history.
        if ("agentMessage".equals(type) || "plan".equals(type)) {
            result.append("plan".equals(type) ? "Plan:\n" : "Codex:\n");
            bodyStart = result.length();
            String text = JsonValues.string(item.get("text"));
            if (text != null) result.append(text);
        } else if ("userMessage".equals(type)) {
            result.append("You:\n");
            bodyStart = result.length();
            boolean first = true;
            for (Object content : JsonValues.array(item.get("content"))) {
                Map<String, Object> part = JsonValues.object(content);
                if ("text".equals(JsonValues.string(part.get("type")))) {
                    String text = JsonValues.string(part.get("text"));
                    if (text != null) {
                        if (!first) result.append('\n');
                        result.append(text);
                        first = false;
                    }
                }
            }
        } else {
            result.append(ThreadTranscriptFormatter.format(snapshot));
        }
        int bodyEnd = result.length();
        // Keep structured payloads/diffs that the chat formatter summarizes
        // or doesn't know yet. Text messages themselves need no duplicate JSON.
        if (!List.of("userMessage", "agentMessage", "plan", "commandExecution")
                .contains(type == null ? "" : type)) {
            result.append("[Full item: ").append(type).append("]\n")
                    .append(MiniJson.stringify(item)).append('\n');
        }
        if ("userMessage".equals(type)) {
            for (Object content : JsonValues.array(item.get("content"))) {
                if (!"text".equals(JsonValues.string(JsonValues.object(content).get("type")))) {
                    result.append("[Attachment] ").append(MiniJson.stringify(content)).append('\n');
                }
            }
        }
        result.append('\n');
        return new FormattedItem(result.toString(), bodyStart, bodyEnd);
    }
}
