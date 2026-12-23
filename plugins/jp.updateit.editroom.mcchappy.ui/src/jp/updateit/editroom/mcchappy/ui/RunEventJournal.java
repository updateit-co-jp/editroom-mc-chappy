package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jp.updateit.editroom.mcchappy.core.JsonValues;

/**
 * A bounded, SWT-independent replay cache owned by a running turn, not its View.
 * Completed items replace their deltas; active deltas are coalesced per item/section.
 * The on-disk Codex history remains the source for older, unabridged output.
 */
final class RunEventJournal {
    record Event(long sequence, String method, Map<String, Object> params) { }
    record Snapshot(long sequence, List<Event> events, boolean abbreviated) { }

    private static final int MAX_EVENTS = 512;
    private static final int MAX_CHARS = 1_000_000;
    private static final int MAX_EVENT_CHARS = 48_000;
    private static final int MAX_DELTA_CHARS = 16_000;
    private final LinkedHashMap<String, Event> events = new LinkedHashMap<>();
    private long sequence;
    private int retainedChars;
    private boolean abbreviated;

    synchronized Event record(String method, Map<String, Object> params) {
        if (method == null || !isReplayable(method)) {
            return null;
        }
        Map<String, Object> source = params == null ? Map.of() : params;
        long serial = ++sequence;
        String itemId = itemId(source);
        String turnId = turnId(source);
        boolean delta = method.endsWith("Delta") || method.endsWith("/delta");
        Object rawDelta = source.get("delta");
        // Object-valued deltas contain type/metadata and cannot be coalesced
        // into text, including when the View is detached and later reopened.
        boolean textDelta = delta && rawDelta instanceof String;
        String key;
        if ("item/completed".equals(method) && itemId != null) {
            // An item ID may be reused by a new attempt after capacity retry.
            // Only replace deltas from the same turn.
            removeItemDeltas(turnId, itemId);
            key = itemKey("completed", turnId, itemId);
        } else if ("item/started".equals(method) && itemId != null) {
            key = itemKey("started", turnId, itemId);
        } else if (textDelta && itemId != null) {
            key = itemKey("delta", turnId, itemId) + ":" + method + ":"
                    + source.getOrDefault("summaryIndex", "") + ":"
                    + source.getOrDefault("contentIndex", "");
        } else if ("turn/started".equals(method) || "turn/completed".equals(method)) {
            key = method + ":" + (turnId == null ? serial : turnId);
        } else {
            key = "event:" + serial;
        }
        Map<String, Object> retained = boundedMap(source);
        Event previous = events.get(key);
        if (textDelta) {
            String joined = (previous == null ? "" : deltaText(previous.params())) + (String) rawDelta;
            LinkedHashMap<String, Object> merged = new LinkedHashMap<>(retained);
            merged.put("delta", boundedText(joined, MAX_DELTA_CHARS));
            retained = Collections.unmodifiableMap(merged);
        }
        Event cached = new Event(serial, method, retained);
        put(key, cached);
        trim();
        // Observers receive the ORIGINAL delta, not the accumulated replay delta.
        return new Event(serial, method, source);
    }

    synchronized Snapshot snapshot() {
        ArrayList<Event> ordered = new ArrayList<>(events.values());
        ordered.sort(Comparator.comparingLong(Event::sequence));
        return new Snapshot(sequence, List.copyOf(ordered), abbreviated);
    }

    /** Only unique, uncoalesced team-progress records, in journal sequence order. */
    synchronized List<Event> teamEvents(long after, long through) {
        ArrayList<Event> ordered = new ArrayList<>();
        for (Event event : events.values()) {
            if ("item/localTeamEvent".equals(event.method())
                    && event.sequence() > after && event.sequence() <= through) {
                ordered.add(event);
            }
        }
        // Team events have unique insertion keys (unlike coalesced deltas),
        // but keep the order explicit if the journal's retention policy changes.
        ordered.sort(Comparator.comparingLong(Event::sequence));
        return List.copyOf(ordered);
    }

    private static boolean isReplayable(String method) {
        return method.startsWith("item/") || method.startsWith("turn/")
                || "error".equals(method) || "warning".equals(method)
                || "configWarning".equals(method);
    }

    private void put(String key, Event event) {
        Event old = events.put(key, event);
        if (old != null) retainedChars -= textSize(old.params());
        retainedChars += textSize(event.params());
    }

    private void removeItemDeltas(String turnId, String id) {
        Iterator<Map.Entry<String, Event>> iterator = events.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, Event> entry = iterator.next();
            if (entry.getKey().startsWith("delta:") && id.equals(itemId(entry.getValue().params()))
                    && Objects.equals(turnId, turnId(entry.getValue().params()))) {
                retainedChars -= textSize(entry.getValue().params());
                iterator.remove();
            }
        }
    }

    private void trim() {
        while (events.size() > MAX_EVENTS || retainedChars > MAX_CHARS) {
            String victim = null;
            for (String key : events.keySet()) {
                if (!key.startsWith("turn/")) {
                    victim = key;
                    break;
                }
            }
            if (victim == null) break;
            Event removed = events.remove(victim);
            retainedChars -= textSize(removed.params());
            abbreviated = true;
            // Remove a whole old item, not just its phase metadata. This avoids
            // displaying a commentary delta as a final answer after truncation.
            String id = itemId(removed.params());
            if (id != null) {
                Iterator<Map.Entry<String, Event>> iterator = events.entrySet().iterator();
                while (iterator.hasNext()) {
                    Event event = iterator.next().getValue();
                    if (id.equals(itemId(event.params()))
                            && Objects.equals(turnId(removed.params()), turnId(event.params()))) {
                        retainedChars -= textSize(event.params());
                        iterator.remove();
                    }
                }
            }
        }
    }

    private static String itemId(Map<String, Object> params) {
        String id = JsonValues.string(params.get("itemId"));
        return id == null ? JsonValues.nestedString(params, "item", "id") : id;
    }

    private static String turnId(Map<String, Object> params) {
        String id = JsonValues.string(params.get("turnId"));
        return id != null ? id : JsonValues.nestedString(params, "turn", "id");
    }

    private static String itemKey(String prefix, String turnId, String itemId) {
        // Length prefix avoids collisions even for unusual server-issued IDs.
        String turn = turnId == null ? "?" : turnId.length() + "#" + turnId;
        return prefix + ":" + turn + ":" + itemId;
    }

    private static String deltaText(Map<String, Object> params) {
        Object value = params.get("delta");
        return value instanceof String text ? text : "";
    }

    private Map<String, Object> boundedMap(Map<String, Object> value) {
        int[] budget = { MAX_EVENT_CHARS };
        return JsonValues.object(copy(value, 0, budget));
    }

    private Object copy(Object value, int depth, int[] budget) {
        if (value == null || value instanceof Number || value instanceof Boolean) return value;
        if (value instanceof String text) {
            int allowance = Math.min(budget[0], MAX_EVENT_CHARS);
            budget[0] -= Math.min(text.length(), allowance);
            return boundedText(text, allowance);
        }
        if (depth >= 12) {
            abbreviated = true;
            return "[nested value omitted]";
        }
        if (value instanceof Map<?, ?> map) {
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            int count = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (count++ == 128) {
                    abbreviated = true;
                    break;
                }
                String key = String.valueOf(entry.getKey());
                Object item = entry.getValue();
                // Never truncate routing/phase/status metadata merely because a
                // preceding text/diff consumed the display payload budget.
                boolean identity = switch (key) {
                    case "id", "type", "phase", "status", "threadId", "turnId", "itemId",
                            "path", "cwd", "grantRoot" -> true;
                    default -> false;
                };
                result.put(key, identity && item instanceof String text
                        ? boundedText(text, 4096) : copy(item, depth + 1, budget));
            }
            return Collections.unmodifiableMap(result);
        }
        if (value instanceof Iterable<?> iterable) {
            ArrayList<Object> result = new ArrayList<>();
            for (Object item : iterable) {
                if (result.size() == 128) {
                    abbreviated = true;
                    break;
                }
                result.add(copy(item, depth + 1, budget));
            }
            return Collections.unmodifiableList(result);
        }
        return copy(String.valueOf(value), depth + 1, budget);
    }

    private String boundedText(String text, int limit) {
        if (text.length() <= limit) return text;
        abbreviated = true;
        if (limit < 64) return "[text omitted]";
        int head = limit / 4;
        return text.substring(0, head) + "\n[earlier output omitted]\n"
                + text.substring(text.length() - (limit - head - 32));
    }

    private static int textSize(Object value) {
        if (value instanceof String text) return text.length();
        int result = 0;
        if (value instanceof Map<?, ?> map) {
            for (Object item : map.values()) result += textSize(item);
        } else if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) result += textSize(item);
        }
        return result;
    }
}
