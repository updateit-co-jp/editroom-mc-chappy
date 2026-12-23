package jp.updateit.editroom.mcchappy.core.svn;

/** A rejected or unsuccessful SVN tool call. */
public final class SvnToolException extends Exception {
    private static final long serialVersionUID = 1L;
    public SvnToolException(String message) { super(message); }
    public SvnToolException(String message, Throwable cause) { super(message, cause); }
}
