package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Decode before checking for NUL characters: NUL bytes are ordinary in UTF-16 text. */
public final class SvnCatText {
    private SvnCatText() { }

    public static SvnResult.TextResult read(byte[] bytes, Charset configured, int startLine, int maxLines) {
        int offset = 0;
        Charset charset = configured;
        if (starts(bytes, 0xff, 0xfe, 0, 0) || starts(bytes, 0, 0, 0xfe, 0xff)) return binary(); // UTF-32 isn't supported here.
        if (starts(bytes, 0xff, 0xfe)) { charset = StandardCharsets.UTF_16LE; offset = 2; }
        else if (starts(bytes, 0xfe, 0xff)) { charset = StandardCharsets.UTF_16BE; offset = 2; }
        else if (starts(bytes, 0xef, 0xbb, 0xbf)) { charset = StandardCharsets.UTF_8; offset = 3; }
        String text;
        try {
            // A decoder reports malformed or unmappable input by default.
            text = charset.newDecoder().decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException undecodable) {
            if (offset > 0) return binary(); // Contradicts its own BOM.
            for (byte b : bytes) if (b == 0) return binary();
            // Eclipse often supplies a default, not the real encoding. Keep the ASCII part of legacy text readable.
            // Line by line, because a decoder can swallow a line break after an unexpected byte.
            text = String.join("\n", decode(byteLines(bytes), charset));
        }
        if (text.indexOf('\0') >= 0) return binary();
        String[] lines = lines(text);
        int start = Math.min(lines.length, startLine - 1);
        return new SvnResult.TextResult(String.join("\n", Arrays.copyOfRange(lines, start, start + Math.min(lines.length-start, maxLines))), false);
    }

    /** Split where SVN does. \R also matches VT, FF, NEL and U+2028/2029, which would shift every later line number. */
    public static String[] lines(String text) { return text.split("\r\n|\r|\n", -1); }

    /**
     * The text of each line that svn blame annotates, or null when its line numbers cannot match the text.
     * SVN splits the raw bytes. In UTF-16 that also splits CRLF halves and characters such as U+4E0A.
     */
    public static List<String> annotatedLines(byte[] bytes, Charset charset) {
        List<byte[]> raw = byteLines(bytes);
        List<String> result = List.of(lines(new String(bytes, charset)));
        if (result.size() != raw.size()) {
            boolean wide = charset.canEncode() && "\n".getBytes(charset).length != 1;
            // A line break in UTF-16 contains a NUL byte. Without one, the configured charset is not that of this content.
            if (wide) for (byte b : bytes) if (b == 0) return null;
            result = decode(raw, wide ? StandardCharsets.UTF_8 : charset);
        }
        // Unlike an editor, SVN does not count the empty line after a final line break.
        return raw.getLast().length == 0 ? result.subList(0, result.size() - 1) : result;
    }

    private static List<String> decode(List<byte[]> lines, Charset charset) {
        return lines.stream().map(line -> new String(line, charset)).toList();
    }
    private static List<byte[]> byteLines(byte[] bytes) {
        List<byte[]> result = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] != '\r' && bytes[i] != '\n') continue;
            result.add(Arrays.copyOfRange(bytes, start, i));
            if (bytes[i] == '\r' && i + 1 < bytes.length && bytes[i + 1] == '\n') i++;
            start = i + 1;
        }
        result.add(Arrays.copyOfRange(bytes, start, bytes.length));
        return result;
    }

    private static boolean starts(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if ((bytes[i] & 255) != prefix[i]) return false;
        return true;
    }
    private static SvnResult.TextResult binary() { return new SvnResult.TextResult("", true); }
}
