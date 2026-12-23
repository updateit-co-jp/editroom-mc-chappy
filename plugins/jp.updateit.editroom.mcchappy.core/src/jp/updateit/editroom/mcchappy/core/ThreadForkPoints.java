package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Completed persisted turns eligible for non-destructive, point-in-time forks. */
public final class ThreadForkPoints {
    private ThreadForkPoints() { }

    public record Point(String turnId, String preview) {
        public Point {
            if (turnId == null || turnId.isBlank()) {
                throw new IllegalArgumentException("A persisted turn ID is required");
            }
            preview = preview == null || preview.isBlank() ? "(no user prompt in this turn)" : preview;
        }
        @Override public String toString() {
            return preview + "  [" + turnId + "]";
        }
    }

    /** Server returns newest first; retain this ordering for a chooser. */
    public static List<Point> fromResponse(Map<String, Object> response) {
        List<Point> choices = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object item : JsonValues.array(response == null ? null : response.get("data"))) {
            Map<String, Object> turn = JsonValues.object(item);
            String id = JsonValues.string(turn.get("id"));
            String status = JsonValues.string(turn.get("status"));
            // Do not allow in-progress, failed, interrupted or unknown turns as
            // cut points. Codex refuses an in-progress lastTurnId.
            if (id == null || id.isBlank() || !"completed".equals(status) || !seen.add(id)) {
                continue;
            }
            String preview = null;
            for (Object raw : JsonValues.array(turn.get("items"))) {
                Map<String, Object> message = JsonValues.object(raw);
                if (!"userMessage".equals(message.get("type"))) continue;
                for (Object rawPart : JsonValues.array(message.get("content"))) {
                    Map<String, Object> part = JsonValues.object(rawPart);
                    if ("text".equals(part.get("type"))) {
                        preview = JsonValues.string(part.get("text"));
                        if (preview != null && !preview.isBlank()) break;
                    }
                }
                if (preview != null && !preview.isBlank()) break;
            }
            choices.add(new Point(id, abbreviate(preview)));
        }
        return List.copyOf(choices);
    }

    private static String abbreviate(String input) {
        input = ProjectScope.stripInstructions(ContextModeInstructions.strip(
                AgentsMdSupport.stripPreview(input)));
        if (input == null || input.isBlank()) return "(no user prompt in this turn)";
        String singleLine = input.replaceAll("\\s+", " ").strip();
        int count = singleLine.codePointCount(0, singleLine.length());
        if (count <= 100) return singleLine;
        return singleLine.substring(0, singleLine.offsetByCodePoints(0, 99)) + "…";
    }
}
