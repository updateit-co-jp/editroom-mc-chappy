package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
public record SvnExecutionContext(BooleanSupplier cancelled, Instant deadline, SvnCredentialProvider credentials,
        Function<Path, Charset> charset) {
    public void checkActive() throws SvnToolException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new SvnToolException("SVN operation cancelled");
        if (!Instant.now().isBefore(deadline)) throw new SvnToolException("SVN operation timed out");
    }
    public Charset textCharset(Path path) { return charset.apply(path); }
}
