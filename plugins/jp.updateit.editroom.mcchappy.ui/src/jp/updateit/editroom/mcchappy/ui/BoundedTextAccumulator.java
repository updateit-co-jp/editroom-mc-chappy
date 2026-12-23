package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayDeque;

/**
 * Retains a fixed head and tail of an append-only text stream without creating one
 * heap object per incoming token. Tail storage is chunked and can discard prefixes
 * by moving an index rather than copying the retained text on every append.
 */
final class BoundedTextAccumulator {
    private static final int TAIL_CHUNK_CHARS = 1_024;

    private final int headLimit;
    private final int tailLimit;
    private final StringBuilder head;
    private final ArrayDeque<TailChunk> tail = new ArrayDeque<>();
    private int tailLength;
    private long totalLength;

    BoundedTextAccumulator(int headLimit, int tailLimit) {
        this.headLimit = Math.max(0, headLimit);
        this.tailLimit = Math.max(0, tailLimit);
        this.head = new StringBuilder(Math.min(this.headLimit, TAIL_CHUNK_CHARS));
    }

    void append(String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        totalLength += value.length();
        int offset = 0;
        if (head.length() < headLimit) {
            int copy = Math.min(headLimit - head.length(), value.length());
            head.append(value, 0, copy);
            offset = copy;
        }
        if (offset >= value.length() || tailLimit == 0) {
            return;
        }
        int remaining = value.length() - offset;
        if (remaining >= tailLimit) {
            tail.clear();
            tailLength = 0;
            offset = value.length() - tailLimit;
        }
        appendTail(value, offset, value.length());
        trimTail();
    }

    boolean truncated() {
        return totalLength > (long) head.length() + tailLength;
    }

    long totalLength() {
        return totalLength;
    }

    long omittedLength() {
        long omitted = totalLength - head.length() - tailLength;
        if (omitted <= 0L) return 0L;
        return omitted + (head.length() - headEnd(true)) + tailSkip(true);
    }

    int retainedLength() {
        return head.length() + tailLength;
    }

    String headText() {
        return head.substring(0, headEnd(truncated()));
    }

    String tailText() {
        if (tail.isEmpty()) {
            return "";
        }
        int skip = tailSkip(truncated());
        StringBuilder output = new StringBuilder(tailLength - skip);
        appendTailTo(output, tailLength - skip, skip);
        return output.toString();
    }

    String value(String omissionMarker) {
        boolean clipped = truncated();
        String marker = clipped && omissionMarker != null ? omissionMarker : "";
        int end = headEnd(clipped);
        int skip = tailSkip(clipped);
        StringBuilder output = new StringBuilder(end + tailLength - skip + marker.length());
        output.append(head, 0, end);
        output.append(marker);
        appendTailTo(output, tailLength - skip, skip);
        return output.toString();
    }

    String preview(int limit) {
        int safeLimit = Math.max(0, limit);
        if (safeLimit == 0 || totalLength == 0L) {
            return "";
        }
        boolean clipped = truncated();
        int end = headEnd(clipped);
        int skip = tailSkip(clipped);
        int visible = end + tailLength - skip;
        StringBuilder output = new StringBuilder(Math.min(safeLimit, visible));
        int headCopy = Math.min(safeLimit, end);
        output.append(head, 0, headCopy);
        if (safeLimit > headCopy) appendTailTo(output, safeLimit - headCopy, skip);
        if (safeLimit < visible && Character.isHighSurrogate(output.charAt(output.length() - 1))) {
            output.setLength(output.length() - 1);
        }
        return output.toString();
    }

    int tailChunkCountForTesting() {
        return tail.size();
    }

    void clear() {
        head.setLength(0);
        tail.clear();
        tailLength = 0;
        totalLength = 0L;
    }

    private void appendTail(String value, int start, int end) {
        int offset = start;
        while (offset < end) {
            TailChunk chunk = tail.peekLast();
            if (chunk == null || chunk.remainingCapacity() == 0) {
                chunk = new TailChunk();
                tail.addLast(chunk);
            }
            int copy = Math.min(chunk.remainingCapacity(), end - offset);
            chunk.text.append(value, offset, offset + copy);
            offset += copy;
            tailLength += copy;
        }
    }

    private void trimTail() {
        int excess = tailLength - tailLimit;
        while (excess > 0 && !tail.isEmpty()) {
            TailChunk first = tail.peekFirst();
            int available = first.length();
            if (available <= excess) {
                tail.removeFirst();
                tailLength -= available;
                excess -= available;
            } else {
                first.start += excess;
                tailLength -= excess;
                excess = 0;
            }
        }
    }

    // Physical storage may split a pair between buffers or chunks. Keep the
    // raw halves so an unabridged read can still join them. Skip a half only
    // when there is an omission between the head and tail.
    private int headEnd(boolean clipped) {
        int end = head.length();
        return clipped && end > 0 && Character.isHighSurrogate(head.charAt(end - 1)) ? end - 1 : end;
    }

    private int tailSkip(boolean clipped) {
        TailChunk first = tail.peekFirst();
        return clipped && first != null && Character.isLowSurrogate(first.text.charAt(first.start)) ? 1 : 0;
    }

    private void appendTailTo(StringBuilder output, int limit, int skip) {
        int remaining = Math.max(0, limit);
        for (TailChunk chunk : tail) {
            if (remaining == 0) {
                break;
            }
            int start = chunk.start + skip;
            int copy = Math.min(remaining, chunk.text.length() - start);
            output.append(chunk.text, start, start + copy);
            remaining -= copy;
            skip = 0;
        }
    }

    private static final class TailChunk {
        private final StringBuilder text = new StringBuilder(TAIL_CHUNK_CHARS);
        private int start;

        private int length() {
            return text.length() - start;
        }

        private int remainingCapacity() {
            return TAIL_CHUNK_CHARS - text.length();
        }
    }
}
