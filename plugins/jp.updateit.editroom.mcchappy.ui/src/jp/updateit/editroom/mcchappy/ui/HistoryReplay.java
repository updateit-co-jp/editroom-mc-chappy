package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.MiniJson;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive.Activity;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.Archive;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.SectionSummary;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.Snapshot;

/** Projects one complete request on the history worker, never from a page of rendered text. */
final class HistoryReplay {
    record Recorded(long elapsed, Archive activity) { }

    private HistoryReplay() { }

    static Map<String, Object> project(Map<String, Object> turn, boolean itemPages,
            ThreadHistoryDialog.ActivityPages activities) {
        List<Object> items = JsonValues.array(turn.get("items"));
        Archive activity = canGroup(turn, itemPages) ? activities.restore(turn) : null;
        boolean grouped = activity != null && !activity.snapshot().sections().isEmpty();
        boolean changed = grouped;
        List<Object> visible = new ArrayList<>();
        int beforeAnswer = -1;
        for (Object raw : items) {
            Map<String, Object> item = JsonValues.object(raw);
            if ("userMessage".equals(item.get("type"))) {
                var question = question(item);
                changed |= question != item;
                if (question != null) visible.add(question);
            } else if ("plan".equals(item.get("type")) || "agentMessage".equals(item.get("type"))
                    && !"commentary".equals(item.get("phase"))) {
                if (beforeAnswer < 0) beforeAnswer = visible.size();
                visible.add(raw);
            } else if (!grouped) {
                visible.add(raw);
            }
        }
        if (!changed) return turn;
        if (grouped) {
            String text = ThreadHistoryDialog.formatActivity(activity);
            visible.add(beforeAnswer < 0 ? visible.size() : beforeAnswer,
                    new Activity(text.lines().findFirst().orElseThrow(), text,
                            encode(activity, activities.elapsed(JsonValues.string(turn.get("id"))))));
        }
        Map<String, Object> replay = new LinkedHashMap<>(turn);
        replay.put("items", visible);
        return replay;
    }

    // Legacy cursors may cut a request in two. Never show an operation
    // count for just one slice. The Operations tab merges all its cursors.
    static boolean canGroup(Map<String, Object> turn, boolean itemPages) {
        return !itemPages && "full".equals(turn.get("itemsView"))
                && JsonValues.array(turn.get("items")).stream().allMatch(raw -> known(JsonValues.object(raw)));
    }

    private static boolean known(Map<String, Object> item) {
        return item.get("type") instanceof String kind && switch (kind) {
        case "userMessage", "agentMessage", "plan", "commandExecution", "fileChange", "reasoning",
             "dynamicToolCall", "mcpToolCall", "contextCompaction", "webSearch", "imageView",
             "imageGeneration", "collabAgentToolCall", "subAgentActivity", "sleep" -> true;
        default -> false;
        };
    }

    private static Map<String, Object> question(Map<String, Object> item) {
        boolean changed = false;
        boolean hasContent = false;
        List<Object> content = new ArrayList<>();
        for (Object raw : JsonValues.array(item.get("content"))) {
            var part = JsonValues.object(raw);
            var visible = ThreadTranscriptFormatter.visibleUserPart(part);
            if (visible != part) {
                changed = true;
                if ("".equals(visible.get("text"))) continue;
            }
            // An attachment or unknown part is content, even without text.
            if (!"text".equals(visible.get("type")) || !(visible.get("text") instanceof String text)
                    || !text.isBlank()) hasContent = true;
            content.add(visible == part ? raw : visible);
        }
        if (!changed) return item;
        if (!hasContent) return null;
        var replay = new LinkedHashMap<>(item);
        replay.put("content", content);
        return replay;
    }

    // Store only the bounded presentation, not identifiers, CLI payloads or
    // paths to open. Temporary page-local IDs suffice for disclosure actions.
    private static String encode(Archive activity, long elapsed) {
        var rows = new ArrayList<Object>();
        for (var row : activity.snapshot().sections()) {
            rows.add(Map.of("label", row.label(), "summary", row.summary(), "event", row.event(),
                    "detail", activity.details().getOrDefault(row.id(), "")));
        }
        return MiniJson.stringify(Map.of("elapsed", elapsed, "rows", rows));
    }

    static Recorded decode(String encoded) {
        var data = JsonValues.object(MiniJson.parse(encoded));
        var rows = new ArrayList<SectionSummary>();
        var details = new LinkedHashMap<String, String>();
        for (Object value : JsonValues.array(data.get("rows"))) {
            var row = JsonValues.object(value);
            var id = "history:" + rows.size();
            String detail = JsonValues.string(row.get("detail"));
            if (!detail.isBlank()) details.put(id, detail);
            rows.add(new SectionSummary(id, JsonValues.string(row.get("label")), JsonValues.string(row.get("summary")),
                    true, Boolean.TRUE.equals(row.get("event")), !detail.isBlank()));
        }
        return new Recorded(JsonValues.longValue(data.get("elapsed")), new Archive(new Snapshot(1L, rows), details));
    }
}
