package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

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
            text = new String(bytes, charset);
        }
        if (text.indexOf('\0') >= 0) return binary();
        String[] lines = text.split("\\R", -1);
        int start = Math.min(lines.length, startLine - 1);
        return new SvnResult.TextResult(String.join("\n", Arrays.copyOfRange(lines, start, start + Math.min(lines.length-start, maxLines))), false);
    }

    private static boolean starts(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if ((bytes[i] & 255) != prefix[i]) return false;
        return true;
    }
    private static SvnResult.TextResult binary() { return new SvnResult.TextResult("", true); }
}
