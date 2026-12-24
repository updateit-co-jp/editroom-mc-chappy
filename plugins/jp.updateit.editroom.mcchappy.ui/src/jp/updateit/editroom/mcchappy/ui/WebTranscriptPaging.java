package jp.updateit.editroom.mcchappy.ui;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.MiniJson;

/**
 * Bounded windows over the retained Java rows. A long row is not an omission:
 * its neighboring slices and its actions remain reachable in the WebView.
 * Only the current page owns callbacks and immutable Markdown reuse markers.
 */
final class WebTranscriptPaging {
    private static final int ROW_BUDGET = 54 * 1024; // leave room for theme, locale and navigation
    private static final int BODY_CHARS = 10_240;
    private static final int LARGE_PLAIN_ROW = 512;
    private static final int ACTIONS = 24;
    private final ChatTranscriptRenderer renderer;
    private final Runnable refresh;
    private final ArrayDeque<Integer> pageEnds = new ArrayDeque<>();
    private Map<Long, Cached> cache = Map.of();
    // The first row outside the byte budget has no DOM node. Keep only
    // its size and identity, never its callbacks or a DOM reuse marker.
    private Measured excluded;
    private long actionId;
    private boolean reduced;
    private Cursor cursor = Cursor.FIRST;
    private Focus focus;
    private Focus sentFocus;
    private int historyStart = -1;

    private record Focus(boolean firstOnPage, String rowId) { }

    // A backward cursor ends at the previous page's start; a forward cursor
    // begins at its end. Never guess the previous size of a variable-width page.
    private record Cursor(long id, int anchor, boolean backward, int actionStart) {
        static final Cursor FIRST = new Cursor(-1, 0, false, 0);
    }

    private record Measured(long id, String source, String role, String label,
            int index, Cursor cursor, int bytes) {
        static Measured of(TranscriptDisplay.Row row, int index, Cursor cursor, int bytes) {
            return copyOnly(row)
                    ? new Measured(row.id(), row.source(), row.role(), row.label(), index, cursor, bytes) : null;
        }

        private static boolean copyOnly(TranscriptDisplay.Row row) {
            return row.markdown() && row.actions().size() == 2 && copies(row) == 2;
        }

        boolean matches(TranscriptDisplay.Row row, int index, Cursor cursor) {
            // The renderer retains the same immutable source String on completion.
            // Dynamic actions (reply, file changes, etc.) always get fresh callbacks.
            return this.index == index && this.cursor.equals(cursor) && id == row.id()
                    && source == row.source() && role.equals(row.role()) && label.equals(row.label())
                    && copyOnly(row);
        }
    }

    private record Cached(Measured size, Map<String, Runnable> callbacks) { }

    WebTranscriptPaging(ChatTranscriptRenderer renderer, Runnable refresh) {
        this.renderer = renderer;
        this.refresh = refresh;
    }

    void latest() {
        cursor = Cursor.FIRST;
        focus = null;
        sentFocus = null;
        pageEnds.clear();
        historyStart = -1;
    }

    void reset() {
        latest();
        reduced = false;
        invalidate();
    }

    void focusItem(int index, long id) {
        // History starts at the requested row, not the end of the live chat.
        historyStart = index;
        focus = id < 0 ? null : new Focus(false, Long.toString(id));
    }

    void acknowledgeFocus() {
        // An earlier ACK must not consume a move made while it was in flight.
        if (focus == sentFocus) focus = null;
        sentFocus = null;
    }

    void invalidate() {
        cache = Map.of();
        excluded = null;
    }

    void shrink() {
        reduced = true;
        invalidate();
    }

    boolean atLatest() { return pageEnds.isEmpty() && cursor == Cursor.FIRST; }

    void project(Map<String, Object> packet, Map<String, Runnable> actions) {
        int count = reduced ? 8 : 32;
        int end = historyStart >= 0 ? historyStart + count : 0;
        if (!pageEnds.isEmpty()) end = pageEnds.peek();
        project(renderer.displayPage(end, count), packet, actions);
    }

    void project(TranscriptDisplay page, Map<String, Object> packet, Map<String, Runnable> actions) {
        var rows = new ArrayList<Map<String, Object>>();
        Map<Long, Cached> next = new HashMap<>();
        int limit = reduced ? ROW_BUDGET / 3 : ROW_BUDGET;
        int budget = limit;
        Measured previous = excluded;
        excluded = null;
        // Spend the byte budget in reading order for history. For "earlier"
        // and live chat we need the closest rows *before* the end instead.
        boolean forward = historyStart >= 0 && pageEnds.isEmpty();
        int end = page.start() + page.rows().size();
        int start = forward ? Math.clamp(historyStart, page.start(), end) : page.start();
        var candidates = page.rows().subList(start - page.start(), page.rows().size());
        int index = forward ? start - 1 : end;
        for (var row : forward ? candidates : candidates.reversed()) {
            index += forward ? 1 : -1;
            Cursor position = cursor.id() == row.id() ? cursor : Cursor.FIRST;
            if (previous != null && previous.bytes() > budget && previous.matches(row, index, position)) {
                excluded = previous;
                break;
            }
            Cached cached = cache.get(row.id());
            Map<String, Object> json;
            Map<String, Runnable> callbacks;
            int bytes;
            if (cached != null && cached.size().matches(row, index, position)) {
                json = Map.of("id", Long.toString(row.id()), "reuse", true);
                bytes = cached.size().bytes();
                callbacks = cached.callbacks();
            } else {
                callbacks = new HashMap<>();
                int chars = reduced ? BODY_CHARS / 4 : BODY_CHARS;
                int count = reduced ? ACTIONS / 4 : ACTIONS;
                do {
                    callbacks.clear();
                    json = projectRow(row, index, position, chars, count, callbacks, row.markdown());
                    bytes = rowBytes(json);
                    if (bytes <= limit) break;
                    if (chars <= 128 && count == 1) {
                        // An extremely wide table header or fence annotation can
                        // exceed the budget on its own. Keep this slice readable
                        // and actionable without repeating its structural prefix.
                        callbacks.clear();
                        json = projectRow(row, index, position, chars, count, callbacks, false);
                        bytes = rowBytes(json);
                        if (bytes > limit) throw new IllegalStateException("row-limit");
                        break;
                    }
                    chars = Math.max(128, chars / 2);
                    count = Math.max(1, count / 2);
                } while (true);
                Measured size = Measured.of(row, index, position, bytes);
                cached = size == null ? null : new Cached(size, callbacks);
            }
            // Charge retained rows at their original size so a complete
            // resynchronization can always fit the same page.
            if (bytes > budget) {
                if (cached != null) excluded = cached.size();
                break;
            }
            budget -= bytes;
            if (forward) rows.add(json);
            else rows.addFirst(json);
            if (cached != null) next.put(row.id(), cached);
            actions.putAll(callbacks);
        }
        int earlier = forward ? start : end - rows.size();
        int later = earlier + rows.size();
        // The first visible history row can change on a reduced replay.
        sentFocus = focus;
        if (sentFocus != null && !rows.isEmpty()) {
            packet.put("focusRow", sentFocus.firstOnPage() ? rows.getFirst().get("id") : sentFocus.rowId());
        }
        if (earlier > 0) {
            rows.addFirst(nav(actions, "earlier", () -> { pageEnds.push(earlier); move(Cursor.FIRST); }));
        }
        if (historyStart >= 0 && later < page.total()) {
            rows.add(nav(actions, "later", () -> {
                pageEnds.clear();
                historyStart = later;
                move(Cursor.FIRST);
            }));
        } else if (!pageEnds.isEmpty() && pageEnds.peek() < page.total()) {
            rows.add(nav(actions, "later", () -> { pageEnds.pop(); move(Cursor.FIRST); }));
        }
        cache = next;
        packet.put("rows", rows);
    }

    static int rowBytes(Map<String, Object> row) {
        if (!(row.get("text") instanceof String text) || text.length() < LARGE_PLAIN_ROW || text.length() > BODY_CHARS) {
            return MiniJson.stringify(row).getBytes(StandardCharsets.UTF_8).length + 1;
        }
        // A large plain row does not need a second full serialization just to
        // measure it. Let MiniJson account for everything except its text body.
        var metadata = new LinkedHashMap<>(row);
        metadata.put("text", "");
        long bytes = MiniJson.stringify(metadata).getBytes(StandardCharsets.UTF_8).length + 1L;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            bytes += switch (c) {
                case '"', '\\', '\b', '\f', '\n', '\r', '\t' -> 2;
                default -> {
                    if (c < 0x20) yield 6; // MiniJson emits a Unicode escape.
                    if (c < 0x80) yield 1;
                    if (c < 0x800) yield 2;
                    if (Character.isHighSurrogate(c) && i + 1 < text.length()
                            && Character.isLowSurrogate(text.charAt(i + 1))) {
                        i++;
                        yield 4;
                    }
                    // Java's UTF-8 encoder replaces an isolated surrogate with '?'.
                    yield Character.isSurrogate(c) ? 1 : 3;
                }
            };
        }
        return Math.toIntExact(bytes);
    }

    private Map<String, Object> projectRow(TranscriptDisplay.Row row, int index, Cursor position,
            int chars, int count, Map<String, Runnable> callbacks, boolean format) {
        String source = row.source();
        int length = source.length();
        boolean live = !row.markdown() && row.copyable() && position == Cursor.FIRST;
        boolean backward = live || position.backward();
        int anchor = live ? length : Math.min(position.anchor(), length);
        int from = backward ? boundary(source, anchor, chars, false) : anchor;
        int to = backward ? anchor : boundary(source, anchor, chars, true);
        var result = new LinkedHashMap<String, Object>();
        result.put("id", Long.toString(row.id()));
        result.put("role", row.role());
        result.put("label", label(row.label()));
        List<TranscriptDisplay.Action> tools = row.actions();
        // A compact list is preferred, but must not force an over-budget row.
        // Low-budget replay can still page through named Java actions.
        if ((format || row.role().equals("changes")) && from == 0 && to == length
                && count > 1 && position.actionStart() == 0 && row.fileBox() != null) {
            var box = row.fileBox();
            var lines = new ArrayList<Map<String, Object>>();
            for (var line : box.rows()) {
                var changed = line.action();
                String path = line.caption();
                String diff = "[" + UiMessages.text("view.changes.diff") + "]";
                String reveal = "[" + UiMessages.text("view.changes.reveal") + "]";
                // Preserve long paths when the normal page has room. If it
                // exceeds the byte budget, retry with the usual compact label.
                String caption = count == ACTIONS && path.length() <= ROW_BUDGET ? path : label(path);
                lines.add(Map.of("status", changed.marker(), "path", caption, "detail", label(line.detail()),
                        "open", register(callbacks, changed.compare()), "tooltip", label(changed.tooltip()),
                        "diff", action(new TranscriptDisplay.Action(diff, changed.tooltip(), changed.compare()), callbacks),
                        "reveal", action(new TranscriptDisplay.Action(reveal, path, changed.reveal()), callbacks)));
            }
            var block = Map.<String, Object>of("kind", "files", "info", "text", "rows", lines,
                    "copy", register(callbacks, new TranscriptDisplay.CopyAction(() -> renderer.copyToClipboard(box.text()))),
                    "compare", action(new TranscriptDisplay.Action(box.compareLabel(), box.compareLabel(), box.compare()), callbacks));
            tools = tools.stream().filter(a -> !(a.invoke() instanceof ChangedFilesList.InlineButton)).toList();
            result.put("blocks", TranscriptWebProjection.projectWithFiles(source,
                    file -> renderer.fileLinksEnabled() ? register(callbacks, () -> renderer.openDisplayFile(file)) : null,
                    value -> register(callbacks, new TranscriptDisplay.CopyAction(() -> renderer.copyToClipboard(value))), box, block));
        } else if (format) {
            var blocks = TranscriptWebProjection.project(source,
                    row.role().equals("assistant") || row.role().equals("plan"),
                    file -> renderer.fileLinksEnabled() ? register(callbacks, () -> renderer.openDisplayFile(file)) : null,
                    value -> register(callbacks, new TranscriptDisplay.CopyAction(() -> renderer.copyToClipboard(value.get()))), from, to);
            result.put("blocks", blocks);
            // A page of a longer message still needs its whole-message button.
            if (from == 0 && to == length && copies(row) > 0 && onlyCode(blocks)) result.put("copyInBlock", true);
        } else {
            result.put("text", source.substring(from, to));
        }
        var buttons = new ArrayList<Map<String, Object>>();
        int fixed = copies(row);
        for (var action : tools.subList(0, fixed)) buttons.add(action(action, callbacks));
        int start = Math.min(fixed + position.actionStart(), tools.size());
        int end = Math.min(start + count, tools.size());
        if (from > 0) buttons.add(moveButton(callbacks, "earlierPart", index,
                new Cursor(row.id(), from, true, start - fixed)));
        if (to < length) buttons.add(moveButton(callbacks, "laterPart", index,
                new Cursor(row.id(), to, false, start - fixed)));
        if (start > fixed) buttons.add(moveButton(callbacks, "previousActions", index,
                new Cursor(row.id(), from, false, Math.max(0, start - fixed - count))));
        for (var entry : tools.subList(start, end)) {
            // A split answer can put the path on another page. Keep its
            // comparison reachable and name the file on the button.
            if (entry.invoke() instanceof ChangedFilesList.InlineButton button && !button.path()) {
                String label = button.context().isBlank() ? entry.label() : button.context() + " " + entry.label();
                String title = button.delegate() instanceof TranscriptDisplay.CopyAction ? "copyFiles" : entry.title();
                entry = new TranscriptDisplay.Action(label, title, button.delegate());
            }
            buttons.add(action(entry, callbacks));
        }
        if (end < tools.size()) buttons.add(moveButton(callbacks, "moreActions", index,
                new Cursor(row.id(), from, false, end - fixed)));
        result.put("actions", buttons);
        return result;
    }

    // Prefer line boundaries, but never scan beyond this slice or split a
    // surrogate pair/CRLF. Neighbor slices share the exact same raw offset.
    private static int boundary(String source, int anchor, int chars, boolean forward) {
        int end = forward ? Math.min(source.length(), anchor + chars) : Math.max(0, anchor - chars);
        if (end == 0 || end == source.length()) return end;
        int step = forward ? -1 : 1;
        for (int i = 0; i < chars / 4; ++i) {
            int pos = end + step * i;
            if (source.charAt(pos - 1) == '\n') return pos;
        }
        if (Character.isHighSurrogate(source.charAt(end - 1)) && Character.isLowSurrogate(source.charAt(end))
                || source.charAt(end - 1) == '\r' && source.charAt(end) == '\n') end += step;
        int edge = ConversationMarkdown.fileReferenceEdge(source, end, forward);
        // Never make an empty window if an unusually long reference would not fit.
        return (forward ? edge > anchor : edge < anchor) ? edge : end;
    }

    private static boolean onlyCode(List<Map<String, Object>> blocks) {
        int code = 0;
        for (var block : blocks) {
            if ("code".equals(block.get("kind"))) code++;
            else if (!"text".equals(block.get("kind")) || !((List<?>) block.get("parts")).stream()
                    .allMatch(part -> part instanceof String text && text.isBlank())) return false;
        }
        return code == 1;
    }

    private static int copies(TranscriptDisplay.Row row) {
        return row.copyable() && row.actions().size() >= 2 && "copyMessage".equals(row.actions().get(0).title())
                && "copyConversation".equals(row.actions().get(1).title()) ? 2 : 0;
    }

    private Map<String, Object> moveButton(Map<String, Runnable> callbacks, String key, int index, Cursor target) {
        return Map.of("id", register(callbacks, () -> {
            // Pin the target at the reading edge (first in history, last
            // in live chat) so even a larger slice fits the byte budget.
            if (historyStart >= 0) {
                pageEnds.clear();
                historyStart = index;
            } else if (pageEnds.isEmpty() || pageEnds.peek() != index + 1) pageEnds.push(index + 1);
            move(target);
        }), "label", UiMessages.text("view.web." + key));
    }

    private void move(Cursor target) {
        cursor = target;
        focus = target != Cursor.FIRST ? new Focus(false, Long.toString(target.id()))
                : historyStart >= 0 ? new Focus(true, null) : null;
        refresh.run();
    }

    private Map<String, Object> nav(Map<String, Runnable> actions, String key, Runnable callback) {
        return Map.of("id", key, "role", "history", "text", "", "actions",
                List.of(Map.of("id", register(actions, callback), "label", UiMessages.text("view.web." + key))));
    }

    private static String label(String value) {
        return ChatTranscriptRenderer.compactForView(value, 160, 96);
    }

    private Map<String, Object> action(TranscriptDisplay.Action action, Map<String, Runnable> callbacks) {
        String kind = switch (action.title()) {
            case "copyMessage", "copyConversation", "copyFiles" -> action.title();
            default -> "action";
        };
        Map<String, Object> button = Map.of("id", register(callbacks, action.invoke()), "label", label(action.label()),
                "title", label(kind.equals("action") ? action.title() : action.label()), "kind", kind);
        if (action.expanded() == null) return button;
        var disclosure = new HashMap<>(button);
        disclosure.put("expanded", action.expanded());
        return disclosure;
    }

    private String register(Map<String, Runnable> callbacks, Runnable action) {
        String id = "a" + ++actionId;
        callbacks.put(id, action);
        return id;
    }
}
