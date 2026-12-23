package jp.updateit.editroom.mcchappy.core.svn;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;

/** Authorizes repository reads against the root discovered from a scoped working copy. */
public final class SvnRepositoryTarget {
    private SvnRepositoryTarget() { }
    public static void validate(String url) throws SvnToolException {
        parse(url.startsWith("^/") ? "https://repository.invalid" + url.substring(1) : url);
    }
    public static String resolve(String url, String repositoryRoot) throws SvnToolException {
        URI root = parse(repositoryRoot);
        URI target = parse(url.startsWith("^/") ? trim(root.toASCIIString()) + url.substring(1) : url);
        if (!root.getScheme().equalsIgnoreCase(target.getScheme()) || !host(root).equalsIgnoreCase(host(target))
                || port(root) != port(target) || !inside(root.getPath(), target.getPath()))
            throw new SvnToolException("SVN URL must belong to the repository of the scoped local working-copy path");
        return target.toASCIIString();
    }
    /** Subclipse returns decoded paths relative to the requested target, or full URLs. */
    public static String child(String base, String relative) throws SvnToolException {
        if (relative.isEmpty() || relative.equals(".")) return base;
        if (relative.contains("://")) return resolve(relative, base);
        if (relative.startsWith("/")) throw new SvnToolException("Unexpected absolute SVN result path");
        try {
            String encoded = new URI(null, null, "/" + relative, null).toASCIIString();
            return resolve(trim(base) + encoded, base);
        } catch (URISyntaxException e) { throw new SvnToolException("Invalid SVN result path", e); }
    }
    private static URI parse(String url) throws SvnToolException {
        try {
            if (url == null || url.length() > 8192) throw new URISyntaxException("", "Invalid URL");
            URI uri = new URI(url.replace(" ", "%20"));
            String scheme = uri.getScheme();
            if (scheme == null || !List.of("https", "http", "svn", "svn+ssh", "file").contains(scheme.toLowerCase(java.util.Locale.ROOT))
                    || uri.isOpaque() || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getRawPath() == null || !uri.getRawPath().startsWith("/")
                    || (!scheme.equalsIgnoreCase("file") && uri.getHost() == null)
                    || (scheme.equalsIgnoreCase("file") && uri.getRawAuthority() != null && uri.getHost() == null))
                throw new URISyntaxException("", "Unsupported URL");
            String path = uri.getPath(), raw = uri.getRawPath().toLowerCase(java.util.Locale.ROOT);
            if (path.contains("\\") || path.contains("//") || raw.contains("%2f") || raw.contains("%5c")
                    || path.chars().anyMatch(c -> c < 32 || c == 127)) throw new URISyntaxException("", "Unsafe path");
            for (String segment : path.split("/")) if (segment.equals(".") || segment.equals("..")) throw new URISyntaxException("", "Traversal");
            return uri;
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new SvnToolException("Invalid SVN URL: use a repository URL or ^/path without credentials, query, fragment or traversal", e);
        }
    }
    private static boolean inside(String root, String target) { root = trim(root); return target.equals(root) || target.startsWith(root + "/"); }
    private static String trim(String value) { return value.endsWith("/") ? value.substring(0, value.length() - 1) : value; }
    private static String host(URI uri) { return uri.getHost() == null ? "" : uri.getHost(); }
    private static int port(URI uri) { return uri.getPort() != -1 ? uri.getPort() : switch(uri.getScheme().toLowerCase(java.util.Locale.ROOT)) {
        case "https" -> 443; case "http" -> 80; case "svn" -> 3690; case "svn+ssh" -> 22; default -> -1;
    }; }
}
