package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/** Portable project-relative globs, compiled once per request. */
public final class ChangeHistoryExclusions {
    public static final String DEFAULTS = "**/bin/\n**/dist/\n**/node_modules/\n**/.gradle/\n**/__pycache__/\n**/.venv/\n**/venv/\n**/.next/\n**/coverage/\n**/.git/\n**/.svn/\n**/.hg/\n**/.metadata/\nbuild/\nout/\ntarget/";
    private final List<Pattern> patterns;
    public ChangeHistoryExclusions(String value) {
        if (value.length() > 65536) throw new IllegalArgumentException("Exclusion list is too long");
        patterns = value.lines().map(String::trim).filter(s -> !s.isEmpty()).map(ChangeHistoryExclusions::compile).toList();
    }
    private static Pattern compile(String raw) {
        String glob = raw.replace('\\', '/');
        if (glob.startsWith("./")) glob = glob.substring(2);
        if (glob.isEmpty() || glob.startsWith("/") || glob.contains(":")
                || java.util.Arrays.asList(glob.split("/")).contains("..")
                || glob.matches(".*[\\[\\]{}\\p{Cntrl}].*")) throw new IllegalArgumentException("Invalid exclusion: " + raw);
        boolean directory = glob.endsWith("/");
        if (directory) glob = glob.substring(0, glob.length() - 1);
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                i++;
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') { i++; regex.append("(?:.*/)?"); }
                else regex.append(".*");
            } else if (c == '*') regex.append("[^/]*");
            else if (c == '?') regex.append("[^/]");
            else regex.append(Pattern.quote(String.valueOf(c)));
        }
        if (directory) regex.append("(?:/.*)?");
        return Pattern.compile(regex.append('$').toString(), System.getProperty("os.name", "").startsWith("Windows") ? Pattern.CASE_INSENSITIVE : 0);
    }
    public List<String> absolutePatterns(List<Path> roots) {
        return roots.stream().flatMap(root -> patterns.stream().map(pattern ->
                (pattern.flags() == 0 ? "" : "(?i)") + "^" + Pattern.quote(root.toAbsolutePath().normalize().toString().replace('\\', '/'))
                + "/" + pattern.pattern().substring(1))).toList();
    }
    public boolean excludes(Path path, List<Path> roots) {
        Path absolute = path.toAbsolutePath().normalize();
        for (Path root : roots) if (absolute.startsWith(root.toAbsolutePath().normalize())) {
            String relative = root.toAbsolutePath().normalize().relativize(absolute).toString().replace('\\', '/');
            if (patterns.stream().anyMatch(p -> p.matcher(relative).matches())) return true;
        }
        return false;
    }
}
