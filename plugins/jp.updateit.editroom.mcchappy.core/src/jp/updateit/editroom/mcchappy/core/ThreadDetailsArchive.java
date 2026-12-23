package jp.updateit.editroom.mcchappy.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

/** Bounded UI pages backed by private temporary files, not a giant SWT document. */
public final class ThreadDetailsArchive implements AutoCloseable {
    public static final int PAGE_CHARS = 24_000;
    private final Path directory;
    private final ArrayList<Path> pages = new ArrayList<>();
    private boolean closed;
    private volatile int publishedPageCount;

    public ThreadDetailsArchive() throws IOException {
        directory = Files.createTempDirectory("codex-history-");
    }

    public synchronized void append(String text) throws IOException {
        requireOpen();
        String value = text == null ? "" : text;
        for (int start = 0; start < value.length();) {
            int end = Math.min(value.length(), start + PAGE_CHARS);
            if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))
                    && Character.isLowSurrogate(value.charAt(end))) end--;
            Path part = directory.resolve(String.format(java.util.Locale.ROOT, "%08d.txt", pages.size()));
            try {
                Files.writeString(part, value.substring(start, end), StandardCharsets.UTF_8);
                pages.add(part);
                publishedPageCount = pages.size();
            } catch (IOException error) {
                Files.deleteIfExists(part);
                throw error;
            }
            start = end;
        }
    }

    /** Metadata only: callers need not wait for a temporary-file operation. */
    public int pageCount() { return publishedPageCount; }

    public synchronized String read(int page) throws IOException {
        requireOpen();
        if (page < 0 || page >= pages.size()) throw new IOException("History page is unavailable");
        return Files.readString(pages.get(page), StandardCharsets.UTF_8);
    }

    private void requireOpen() throws IOException {
        if (closed) throw new IOException("History archive is closed");
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        publishedPageCount = 0;
        IOException failure = null;
        for (Path part : pages) {
            try { Files.deleteIfExists(part); } catch (IOException error) { failure = error; }
        }
        pages.clear();
        try { Files.deleteIfExists(directory); } catch (IOException error) { failure = error; }
        if (failure != null) throw failure;
    }
}
