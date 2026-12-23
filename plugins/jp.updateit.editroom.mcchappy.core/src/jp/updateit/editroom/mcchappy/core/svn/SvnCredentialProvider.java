package jp.updateit.editroom.mcchappy.core.svn;

import java.net.URI;
public interface SvnCredentialProvider {
    Credentials request(URI server, String realm) throws SvnToolException;
    final class Credentials implements AutoCloseable {
        private final String username;
        private final char[] password;
        public Credentials(String username, char[] password) { this.username = username; this.password = password.clone(); }
        public String username() { return username; }
        public char[] password() { return password.clone(); }
        @Override public void close() { java.util.Arrays.fill(password, '\0'); }
        @Override public String toString() { return "SVN credentials [redacted]"; }
    }
}
