package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

/**
 * One optional, local font transfer per weight and WebView. No file names,
 * paths or arbitrary ranges cross the bridge. All I/O and encoding runs on
 * a worker; synchronous BrowserFunction calls only poll for the next chunk.
 */
final class WebTranscriptFonts {
    static final String PREFIX = "{\"v\":1,\"type\":\"font\",";
    private static final Pattern REQUEST = Pattern.compile(Pattern.quote(PREFIX)
            + "\"weight\":(400|700),\"offset\":(0|[1-9][0-9]{0,6})(,\"release\":true)?\\}");
    private static final int CHUNK = 48_000; // 64,000 Base64 characters plus a short length prefix
    private static final int MAX_SIZE = 8 * 1024 * 1024;
    private static final String BUNDLE_ID = "jp.updateit.editroom.mcchappy.fonts";
    private static final String REGULAR = "/fonts/transcript-regular.woff2";
    private static final String BOLD = "/fonts/transcript-bold.woff2";
    private final Face regular = new Face(REGULAR);
    private final Face bold = new Face(BOLD);

    static boolean available() {
        return InstalledFont.BUNDLE != null;
    }

    private static final class InstalledFont {
        // p2 install / uninstall applies after Eclipse restarts. Check both
        // faces once and do not activate the resource-only bundle.
        static final Bundle BUNDLE = find();

        private static Bundle find() {
            Bundle bundle = Platform.getBundle(BUNDLE_ID);
            return bundle != null && bundle.getEntry(REGULAR) != null && bundle.getEntry(BOLD) != null
                    ? bundle : null;
        }
    }
    private boolean enabled;

    synchronized void enable(boolean value) {
        if (!value) {
            regular.reset();
            bold.reset();
        }
        enabled = value;
    }

    synchronized String pull(String request) {
        if (!enabled || request.length() > 96) return null;
        var matcher = REQUEST.matcher(request);
        if (!matcher.matches()) return null;
        Face face = matcher.group(1).equals("400") ? regular : bold;
        if (matcher.group(3) != null) {
            face.reset(); // the WebView gave up; drop any transfer it can no longer use
            return null;
        }
        return face.pull(Integer.parseInt(matcher.group(2)));
    }

    private static final class Face {
        final String resource;
        private CompletableFuture<List<String>> chunks;
        private int next;

        Face(String resource) { this.resource = resource; }

        void reset() {
            chunks = null;
            next = 0;
        }

        String pull(int offset) {
            if (next < 0 || offset != next * CHUNK) return null;
            if (chunks == null) {
                chunks = CompletableFuture.supplyAsync(this::read).exceptionally(error -> List.of());
            }
            List<String> data = chunks.getNow(null);
            if (data == null) return ""; // not yet ready; never wait inside a native callback
            String result = data.isEmpty() ? null : data.get(next);
            if (++next >= data.size()) {
                chunks = null; // the browser now owns the bytes
                next = -1;
            }
            return result;
        }

        private List<String> read() {
            if (!available()) return List.of();
            var entry = InstalledFont.BUNDLE.getEntry(resource);
            if (entry == null) return List.of();
            try (InputStream in = entry.openStream()) {
                byte[] data = in.readNBytes(MAX_SIZE + 1);
                if (data.length > MAX_SIZE) return List.of();
                List<String> encoded = new ArrayList<>();
                for (int start = 0; start < data.length; start += CHUNK) {
                    byte[] part = Arrays.copyOfRange(data, start, Math.min(start + CHUNK, data.length));
                    encoded.add(data.length + ":" + Base64.getEncoder().encodeToString(part));
                }
                return encoded;
            } catch (IOException error) {
                return List.of();
            }
        }
    }
}
