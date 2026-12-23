package jp.updateit.editroom.mcchappy.core.svn;

/** Limits tool output without splitting a UTF-16 surrogate pair. */
public final class SvnOutputLimiter {
    public static final int MAX_OUTPUT = 24_000;
    public static final int MAX_RAW_BYTES = 8 * 1024 * 1024;
    private SvnOutputLimiter() { }
    public static String limit(String text) {
        if (text.length() <= MAX_OUTPUT) return text;
        String suffix = "\n[Output truncated; narrow limit, revision, depth or startLine/maxLines.]";
        int end = MAX_OUTPUT - suffix.length();
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + suffix;
    }
}
