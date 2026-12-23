package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

/**
 * Request-level index of a fully read thread. Each request's unabridged text
 * is written to bounded private temporary pages, so the UI can list, page and
 * search a long thread without holding it in memory or in one SWT document.
 * Item-paged history may split one request across server pages; those parts
 * are appended to the same request in arrival order.
 *
 * Each request also gets an item index (kind, one-line title, position) and a
 * folded digest in which long tool, command and diff items keep only their
 * first lines. The digest is for reading; search and positions use the
 * unabridged pages.
 */
public final class ThreadHistoryArchive implements AutoCloseable {
    public static final int PAGE_CHARS = ThreadDetailsArchive.PAGE_CHARS;
    public static final int MAX_HITS = 500;
    public static final int EXCERPT_CHARS = 80;
    public static final int PREVIEW_CHARS = 80;
    public static final int TITLE_CHARS = 120;
    /** Items above either bound are folded in the digest; text items never are. */
    public static final int FOLD_LINES = 12;
    public static final int FOLD_CHARS = 1_500;
    public static final int FOLD_KEEP_LINES = 6;
    static final int FOLD_LINE_CHARS = 300;

    /** Counts only published turns and unabridged pages, excluding digests. */
    public record Progress(int turnCount, int pageCount) { }

    /** status is the server value (completed, interrupted, failed, inProgress) or empty when not reported. */
    public record TurnSummary(int ordinal, String turnId, String preview, String status,
            long startedAtMillis, int itemCount, int pageCount, int digestPageCount) { }

    /**
     * One item of a request. page/offset address the unabridged pages,
     * digestPage/digestOffset the folded digest. kind is the protocol item type.
     */
    public record ItemRef(int index, String kind, String title, int page, int offset, int length,
            int digestPage, int digestOffset, boolean folded) { }

    /** Read-only display slices. Offsets still address the original page for item navigation. */
    public record Part(int offset, String kind, String text, boolean markdown, String activity) {
        public Part(int offset, String kind, String text, boolean markdown) {
            this(offset, kind, text, markdown, null);
        }
    }

    /** Only locally prepared rows have this type. Server JSON can never inject a UI action. */
    public record Activity(String heading, String source, String presentation) { }
    public record ConversationPage(String original, List<Part> parts) { }

    /** item is the index of the item containing the match, or -1 for the request header. */
    public record SearchHit(int ordinal, String turnId, int page, int offset, int length, String excerpt,
            int item, String itemKind) { }

    /** truncated: MAX_HITS was reached; cancelled: the caller stopped before every page was read. */
    public record SearchResult(List<SearchHit> hits, boolean truncated, boolean cancelled) { }

    /** Positions are character offsets from the start of the request's text. */
    private record ItemRecord(String kind, String title, long start, int length, long digestStart, boolean folded,
            int bodyStart, int bodyEnd, Path activity) {
        long position(boolean digest) { return digest ? digestStart : start; }
    }

    /** Bounded pages of one text stream plus the character offset where each page begins. */
    private static final class Pages {
        final ArrayList<Path> files = new ArrayList<>();
        final ArrayList<Long> starts = new ArrayList<>();
        long chars;

        /** page and offset for a character position, or {-1, -1}. */
        int[] locate(long position) {
            int low = 0, high = starts.size() - 1, found = -1;
            while (low <= high) {
                int middle = (low + high) >>> 1;
                if (starts.get(middle) <= position) { found = middle; low = middle + 1; }
                else high = middle - 1;
            }
            return found < 0 ? new int[] { -1, -1 } : new int[] { found, (int) (position - starts.get(found)) };
        }
    }

    private static final class Entry {
        final int ordinal;
        final String turnId;
        final Pages pages = new Pages();
        final Pages digest = new Pages();
        final ArrayList<ItemRecord> records = new ArrayList<>();
        String preview = "";
        String status = "";
        long startedAt;
        int items;

        Entry(int ordinal, String turnId) { this.ordinal = ordinal; this.turnId = turnId; }

        TurnSummary summary() {
            return new TurnSummary(ordinal, turnId, preview, status, startedAt, items,
                    pages.files.size(), digest.files.size());
        }

        int itemAtOrBefore(long position, boolean digest) {
            int low = 0, high = records.size() - 1, found = -1;
            while (low <= high) {
                int middle = (low + high) >>> 1;
                if (records.get(middle).position(digest) <= position) { found = middle; low = middle + 1; }
                else high = middle - 1;
            }
            return found;
        }

        int itemAt(long position) {
            int found = itemAtOrBefore(position, false);
            return found >= 0 && position < records.get(found).start() + records.get(found).length() ? found : -1;
        }
    }

    private final Path directory;
    private final ThreadHistoryArchive original;
    private final List<Path> presentations = new ArrayList<>();
    // Only writers and close wait for history-page I/O.
    private final Object writerLock = new Object();
    private final LinkedHashMap<String, Entry> turns = new LinkedHashMap<>();
    private int files;
    private int publishedPages;
    private boolean closed;

    public ThreadHistoryArchive() throws IOException {
        this(false);
    }

    /** A replay owns the original index as well, for instant offline switching. */
    public ThreadHistoryArchive(boolean replay) throws IOException {
        directory = Files.createTempDirectory("codex-history-index-");
        try {
            original = replay ? new ThreadHistoryArchive() : null;
        } catch (IOException error) {
            Files.deleteIfExists(directory);
            throw error;
        }
    }

    public ThreadHistoryArchive original() {
        return original == null ? this : original;
    }

    /** Appends a server page in the order received. Returns the requests it touched. */
    public List<TurnSummary> append(ThreadDetailsPage page) throws IOException {
        return append(page, UnaryOperator.identity());
    }

    /** The projection receives complete structured items before character paging.
     * The source retains every CLI item, including unrecognized protocol data. */
    public List<TurnSummary> append(ThreadDetailsPage page,
            UnaryOperator<Map<String, Object>> project) throws IOException {
        synchronized (writerLock) {
            requireOpen();
            ArrayList<TurnSummary> touched = new ArrayList<>();
            for (Map<String, Object> turn : page.turns()) {
                String id = JsonValues.string(turn.get("id"));
                if (id == null || id.isBlank()) continue;
                Map<String, Object> visible = project.apply(turn);
                if (original != null) {
                    synchronized (original.writerLock) {
                        original.requireOpen();
                        original.appendTurn(turn, id);
                        // Unchanged turns use the same read-only files. Do not alias
                        // mutable metadata: a later item page can diverge.
                        if (visible == turn && turn(id) == null) {
                            touched.add(shareFirstChunk(original.turns.get(id)));
                            continue;
                        }
                    }
                }
                touched.add(appendTurn(visible, id));
            }
            return List.copyOf(touched);
        }
    }

    private TurnSummary shareFirstChunk(Entry source) {
        Entry copy = new Entry(source.ordinal, source.turnId);
        copy.items = source.items;
        copy.status = source.status;
        copy.preview = source.preview;
        copy.startedAt = source.startedAt;
        appendPages(copy.pages, source.pages);
        appendPages(copy.digest, source.digest);
        copy.records.addAll(source.records);
        synchronized (this) {
            turns.put(copy.turnId, copy);
            publishedPages += copy.pages.files.size();
            return copy.summary();
        }
    }

    private TurnSummary appendTurn(Map<String, Object> turn, String id) throws IOException {
        Entry entry;
        boolean continued;
        synchronized (this) {
            entry = turns.get(id);
            continued = entry != null;
            if (!continued) entry = new Entry(turns.size() + 1, id);
        }

        List<Object> items = JsonValues.array(turn.get("items"));
        String status = JsonValues.string(turn.get("status"));
        long started = epochMillis(turn.get("startedAt"));
        String preview = entry.preview.isEmpty() ? preview(items, original == null) : entry.preview;
        // A continuation of an item-paged request does not repeat the header.
        StringBuilder text = new StringBuilder(continued ? "" : ThreadDetailsPage.turnHeader(turn));
        StringBuilder folded = null;
        ArrayList<ItemRecord> records = new ArrayList<>();
        for (Object raw : items) {
            Map<String, Object> item = JsonValues.object(raw);
            Activity activity = raw instanceof Activity local ? local : null;
            var formatted = activity == null ? ThreadDetailsPage.formatItem(item)
                    : new ThreadDetailsPage.FormattedItem(activity.source() + "\n\n", -1, -1);
            String itemText = formatted.value();
            String kind = activity == null ? JsonValues.string(item.get("type")) : "activity";
            String digestText = activity == null ? fold(kind, itemText) : activity.heading() + "\n\n";
            Path presentation = null;
            if (activity != null) {
                presentation = directory.resolve("activity-" + files++ + ".json");
                presentations.add(presentation);
                Files.writeString(presentation, activity.presentation(), StandardCharsets.UTF_8);
            }
            boolean shortened = !digestText.equals(itemText);
            // Until the first fold both streams contain exactly the same text.
            if (shortened && folded == null) folded = new StringBuilder(text);
            records.add(new ItemRecord(kind == null ? "" : kind,
                    activity == null ? title(item, itemText) : activity.heading(),
                    entry.pages.chars + text.length(), itemText.length(),
                    entry.digest.chars + (folded == null ? text.length() : folded.length()), shortened,
                    formatted.bodyStart(), formatted.bodyEnd(), presentation));
            text.append(itemText);
            if (folded != null) folded.append(digestText);
        }

        Pages fullDelta = new Pages(), digestDelta = new Pages();
        fullDelta.chars = entry.pages.chars;
        digestDelta.chars = entry.digest.chars;
        try {
            writePages(fullDelta, text.toString());
            if (folded == null) {
                // Files belong to this archive and are immutable. The logical
                // offsets still differ if an earlier chunk had folded items.
                sharePages(digestDelta, fullDelta, entry.pages.chars);
            } else {
                writePages(digestDelta, folded.toString());
            }
        } catch (IOException | RuntimeException error) {
            IOException cleanupFailure = deletePages(List.of(fullDelta, digestDelta));
            if (cleanupFailure != null) error.addSuppressed(cleanupFailure);
            throw error;
        }

        synchronized (this) {
            if (!continued) turns.put(id, entry);
            entry.items += items.size();
            if (status != null && !status.isBlank()) entry.status = status;
            if (started > 0 && entry.startedAt == 0) entry.startedAt = started;
            entry.preview = preview;
            appendPages(entry.pages, fullDelta);
            publishedPages += fullDelta.files.size();
            appendPages(entry.digest, digestDelta);
            entry.records.addAll(records);
            return entry.summary();
        }
    }

    private static void appendPages(Pages existing, Pages delta) {
        existing.files.addAll(delta.files);
        existing.starts.addAll(delta.starts);
        existing.chars = delta.chars;
    }

    private static void sharePages(Pages target, Pages written, long writtenStart) {
        long shift = target.chars - writtenStart;
        target.files.addAll(written.files);
        for (long start : written.starts) target.starts.add(start + shift);
        target.chars = written.chars + shift;
    }

    public synchronized Progress progress() {
        return new Progress(turns.size(), publishedPages);
    }

    /** Chronological, the order in which the server returned the requests. */
    public synchronized List<TurnSummary> turns() {
        ArrayList<TurnSummary> result = new ArrayList<>(turns.size());
        for (Entry entry : turns.values()) result.add(entry.summary());
        return List.copyOf(result);
    }

    public synchronized TurnSummary turn(String turnId) {
        Entry entry = turns.get(turnId);
        return entry == null ? null : entry.summary();
    }

    public String read(String turnId, int page) throws IOException {
        return read(turnId, page, false);
    }

    /** digest: read the folded digest instead of the unabridged pages. */
    public String read(String turnId, int page, boolean digest) throws IOException {
        Path file;
        synchronized (this) {
            requireOpen();
            Entry entry = turns.get(turnId);
            List<Path> files = entry == null ? List.of() : (digest ? entry.digest : entry.pages).files;
            if (page < 0 || page >= files.size()) {
                throw new IOException("History page is unavailable");
            }
            file = files.get(page);
        }
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /** Only read one page. Never infer Markdown from tool output, JSON or a
     * fragment that may have started inside a fence on a previous page. */
    public ConversationPage readConversation(String turnId, int page, boolean digest) throws IOException {
        String text = read(turnId, page, digest);
        var parts = new ArrayList<Part>();
        var activities = new LinkedHashMap<Integer, Path>();
        synchronized (this) {
            requireOpen();
            Entry entry = turns.get(turnId);
            long start = (digest ? entry.digest : entry.pages).starts.get(page);
            long end = start + text.length();
            List<ItemRecord> records = entry.records;
            for (int i = Math.max(0, entry.itemAtOrBefore(start, digest)); i < records.size(); i++) {
                ItemRecord item = records.get(i);
                long at = item.position(digest);
                if (at >= end) break;
                long until = i + 1 == records.size() ? end : Math.min(end, records.get(i + 1).position(digest));
                int from = (int) (Math.max(start, at) - start);
                int to = (int) (until - start);
                if (item.bodyStart() >= 0 && at >= start && at + item.bodyEnd() <= end) {
                    int bodyEnd = from + item.bodyEnd();
                    String body = text.substring(from + item.bodyStart(), bodyEnd);
                    // An attachment-only request has no message to copy. Keep
                    // its label and metadata together in a single literal row.
                    if (!body.isBlank()) {
                        parts.add(new Part(from, item.kind(), body, true));
                        from = bodyEnd;
                    }
                }
                if (from < to && !text.substring(from, to).isBlank()) {
                    // Unfolded source and a page split inside a heading stay
                    // literal, preserving exact search offsets across pages.
                    if (digest && item.activity() != null && at >= start
                            && at + item.title().length() <= end) {
                        activities.put(parts.size(), item.activity());
                    }
                    parts.add(new Part(from, item.kind(), text.substring(from, to), false));
                }
            }
        }
        // Keep operation bodies off the heap until the selected page needs them.
        for (var pair : activities.entrySet()) {
            Part part = parts.get(pair.getKey());
            parts.set(pair.getKey(), new Part(part.offset(), part.kind(), part.text(), false, readPage(pair.getValue())));
        }
        return new ConversationPage(text, List.copyOf(parts));
    }

    /** Items of one request in order; empty for an unknown request. */
    public synchronized List<ItemRef> items(String turnId) {
        Entry entry = turns.get(turnId);
        if (entry == null) return List.of();
        ArrayList<ItemRef> result = new ArrayList<>(entry.records.size());
        for (int index = 0; index < entry.records.size(); index++) result.add(ref(entry, index));
        return List.copyOf(result);
    }

    private static ItemRef ref(Entry entry, int index) {
        ItemRecord record = entry.records.get(index);
        int[] full = entry.pages.locate(record.start());
        int[] digest = entry.digest.locate(record.digestStart());
        return new ItemRef(index, record.kind(), record.title(), full[0], full[1], record.length(),
                digest[0], digest[1], record.folded());
    }

    /**
     * Case-insensitive literal search over every stored request, oldest first.
     * A match crossing a page boundary is reported on the page where it starts.
     */
    public SearchResult search(String query, BooleanSupplier cancelled) throws IOException {
        if (query == null || query.isBlank()) return new SearchResult(List.of(), false, false);
        String needle = query;
        List<Entry> snapshot;
        synchronized (this) {
            requireOpen();
            snapshot = new ArrayList<>();
            for (Entry entry : turns.values()) {
                Entry copy = new Entry(entry.ordinal, entry.turnId);
                copy.pages.files.addAll(entry.pages.files);
                copy.pages.starts.addAll(entry.pages.starts);
                copy.records.addAll(entry.records);
                snapshot.add(copy);
            }
        }
        ArrayList<SearchHit> hits = new ArrayList<>();
        for (Entry entry : snapshot) {
            String nextPage = null;
            for (int page = 0; page < entry.pages.files.size(); page++) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    return new SearchResult(List.copyOf(hits), false, true);
                }
                String current;
                if (nextPage == null) {
                    current = readPage(entry.pages.files.get(page));
                } else {
                    synchronized (this) { requireOpen(); }
                    current = nextPage;
                    nextPage = null;
                }
                String haystack = current;
                if (needle.length() > 1 && page + 1 < entry.pages.files.size()) {
                    StringBuilder window = new StringBuilder(current);
                    for (int following = page + 1; following < entry.pages.files.size()
                            && window.length() < current.length() + (long) needle.length() - 1; following++) {
                        if (cancelled != null && cancelled.getAsBoolean()) {
                            return new SearchResult(List.copyOf(hits), false, true);
                        }
                        String part = readPage(entry.pages.files.get(following));
                        // The first lookahead becomes the next current page. Keep only this
                        // bounded page, even when a pasted query spans several pages.
                        if (following == page + 1) nextPage = part;
                        long remaining = current.length() + (long) needle.length() - 1 - window.length();
                        int needed = (int) Math.min(part.length(), remaining);
                        window.append(part, 0, needed);
                    }
                    haystack = window.toString();
                }
                for (int at = 0; at < current.length() && at + (long) needle.length() <= haystack.length();) {
                    if ((at & 4095) == 0 && cancelled != null && cancelled.getAsBoolean()) {
                        return new SearchResult(List.copyOf(hits), false, true);
                    }
                    if (!haystack.regionMatches(true, at, needle, 0, needle.length())) {
                        at++;
                        continue;
                    }
                    int item = entry.itemAt(entry.pages.starts.get(page) + at);
                    hits.add(new SearchHit(entry.ordinal, entry.turnId, page, at, needle.length(),
                            excerpt(haystack, at, needle.length()), item,
                            item < 0 ? "" : entry.records.get(item).kind()));
                    if (hits.size() >= MAX_HITS) return new SearchResult(List.copyOf(hits), true, false);
                    at += needle.length();
                }
            }
        }
        return new SearchResult(List.copyOf(hits), false, false);
    }

    private Path directoryForWrite() throws IOException {
        requireOpen();
        return directory;
    }

    private void writePages(Pages target, String value) throws IOException {
        for (int start = 0; start < value.length();) {
            int end = Math.min(value.length(), start + PAGE_CHARS);
            if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))
                    && Character.isLowSurrogate(value.charAt(end))) end--;
            Path part = directoryForWrite().resolve(String.format(Locale.ROOT, "%08d.txt", files++));
            try {
                Files.writeString(part, value.substring(start, end), StandardCharsets.UTF_8);
                target.files.add(part);
                target.starts.add(target.chars + start);
            } catch (IOException error) {
                Files.deleteIfExists(part);
                throw error;
            }
            start = end;
        }
        target.chars += value.length();
    }

    /**
     * Keeps long non-conversation items short in the digest. Returns the same
     * instance when the item is shown unchanged.
     */
    static String fold(String kind, String text) {
        if (kind == null || List.of("userMessage", "agentMessage", "plan").contains(kind)) return text;
        String[] lines = text.split("\n", -1);
        if (lines.length <= FOLD_LINES && text.length() <= FOLD_CHARS) return text;
        StringBuilder kept = new StringBuilder();
        int keep = Math.min(FOLD_KEEP_LINES, lines.length);
        for (int index = 0; index < keep; index++) {
            String line = lines[index];
            if (line.length() > FOLD_LINE_CHARS) {
                int end = FOLD_LINE_CHARS;
                if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
                line = line.substring(0, end) + "…";
            }
            kept.append(line).append('\n');
        }
        long hiddenChars = text.length() - (long) Math.min(text.length(), kept.length());
        // The item text ends with a blank separator line that is not content.
        int hiddenLines = Math.max(0, lines.length - keep - 2);
        kept.append("⋯ +").append(hiddenLines).append(" lines / ").append(hiddenChars).append(" chars\n\n");
        return kept.toString();
    }

    /** A one-line label: the command, tool name, changed paths or first text line. */
    static String title(Map<String, Object> item, String text) {
        String type = JsonValues.string(item.get("type"));
        String value = switch (type == null ? "" : type) {
        case "commandExecution" -> JsonValues.string(item.get("command"));
        case "mcpToolCall" -> join(JsonValues.string(item.get("server")), JsonValues.string(item.get("tool")));
        case "dynamicToolCall" -> join(JsonValues.string(item.get("namespace")), JsonValues.string(item.get("tool")));
        case "fileChange" -> {
            ArrayList<String> paths = new ArrayList<>();
            for (Object change : JsonValues.array(item.get("changes"))) {
                String path = JsonValues.string(JsonValues.object(change).get("path"));
                if (path != null) paths.add(path);
            }
            yield String.join(", ", paths);
        }
        default -> null;
        };
        if (value == null || value.isBlank()) {
            // First non-label content line of the rendered item.
            for (String line : text.split("\n")) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.endsWith(":") && trimmed.length() < 24) continue;
                value = trimmed;
                break;
            }
        }
        String line = value == null ? "" : value.replaceAll("\\s+", " ").strip();
        if (line.length() > TITLE_CHARS) {
            int end = TITLE_CHARS;
            if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
            line = line.substring(0, end) + "…";
        }
        return line;
    }

    private static String join(String first, String second) {
        if (first == null || first.isBlank()) return second;
        return second == null || second.isBlank() ? first : first + "." + second;
    }

    private String readPage(Path page) throws IOException {
        synchronized (this) { requireOpen(); }
        return Files.readString(page, StandardCharsets.UTF_8);
    }

    static String excerpt(String text, int at, int length) {
        int start = Math.max(0, at - EXCERPT_CHARS);
        int end = Math.min(text.length(), at + length + EXCERPT_CHARS);
        if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start--;
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end++;
        String value = text.substring(start, end).replaceAll("\\s+", " ").strip();
        return (start > 0 ? "…" : "") + value + (end < text.length() ? "…" : "");
    }

    static String preview(List<Object> items) {
        return preview(items, true);
    }

    private static String preview(List<Object> items, boolean unprocessed) {
        for (Object raw : items) {
            Map<String, Object> item = JsonValues.object(raw);
            if (!"userMessage".equals(JsonValues.string(item.get("type")))) continue;
            for (Object content : JsonValues.array(item.get("content"))) {
                Map<String, Object> part = JsonValues.object(content);
                if (!"text".equals(JsonValues.string(part.get("type")))) continue;
                String text = JsonValues.string(part.get("text"));
                if (text == null) continue;
                if (unprocessed) text = ThreadTranscriptFormatter.visibleUserText(text);
                String line = text.replaceAll("\\s+", " ").strip();
                if (line.isEmpty()) continue;
                if (line.length() > PREVIEW_CHARS) {
                    int end = PREVIEW_CHARS;
                    if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
                    line = line.substring(0, end) + "…";
                }
                return line;
            }
        }
        return "";
    }

    /** Accepts epoch seconds or milliseconds; anything else is "not reported". */
    static long epochMillis(Object value) {
        if (!(value instanceof Number number)) return 0L;
        double raw = number.doubleValue();
        if (!(raw > 0) || Double.isInfinite(raw)) return 0L;
        return raw < 100_000_000_000d ? (long) (raw * 1000d) : (long) raw;
    }

    private void requireOpen() throws IOException {
        if (closed) throw new IOException("History archive is closed");
    }

    private static IOException deletePages(List<Pages> streams) {
        IOException failure = null;
        // Full and digest page lists can refer to the same file. Cleanup is
        // serialized with writes, and deleteIfExists handles the second entry.
        for (Pages stream : streams) {
            for (Path part : stream.files) {
                try { Files.deleteIfExists(part); } catch (IOException error) { failure = error; }
            }
        }
        return failure;
    }

    @Override
    public void close() throws IOException {
        synchronized (writerLock) {
            List<Entry> entries;
            synchronized (this) {
                if (closed) return;
                closed = true;
                entries = List.copyOf(turns.values());
                turns.clear();
                publishedPages = 0;
            }
            IOException failure = null;
            for (Entry entry : entries) {
                IOException error = deletePages(List.of(entry.pages, entry.digest));
                if (error != null) failure = error;
            }
            for (Path file : presentations) {
                try { Files.deleteIfExists(file); }
                catch (IOException error) { failure = error; }
            }
            if (original != null) {
                try { original.close(); }
                catch (IOException error) { failure = error; }
            }
            try { Files.deleteIfExists(directory); } catch (IOException error) { failure = error; }
            if (failure != null) throw failure;
        }
    }
}
