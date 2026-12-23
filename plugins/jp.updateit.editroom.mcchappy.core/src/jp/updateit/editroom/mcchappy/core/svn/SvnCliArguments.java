package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Builds literal arguments; never emits a shell command or accepts arbitrary flags. */
public final class SvnCliArguments {
    private SvnCliArguments() { }
    public static List<String> build(SvnResolvedRequest resolved, Path workingDirectory) {
        SvnRequest r = resolved.request();
        boolean repository = r.url() != null;
        if (repository && resolved.url() == null) throw new IllegalArgumentException("Repository URL has not been authorized");
        List<String> a = new ArrayList<>(List.of("--non-interactive", r.operation().toolName()));
        switch (r.operation()) {
        case LOG -> {
            a.add("--xml"); revision(a, r.revisionStart() == null ? "HEAD" : r.revisionStart(), r.revisionEnd() == null ? "1" : r.revisionEnd());
            a.addAll(List.of("--limit", r.limit().toString())); flag(a,r.verbose(),"--verbose"); flag(a,r.stopOnCopy(),"--stop-on-copy");
        }
        case DIFF -> {
            // Summaries do not invoke a diff helper; SVN rejects --internal-diff with --summarize.
            if (!r.summarize()) a.add("--internal-diff");
            if (r.change() != null) a.addAll(List.of("--change",r.change().toString()));
            else revision(a,r.revisionFrom(),r.revisionTo());
            flag(a,r.summarize(),"--summarize"); flag(a,r.summarize(),"--xml"); flag(a,r.ignoreProperties(),"--ignore-properties");
        }
        case CAT -> revision(a,r.revision() == null ? (repository ? "HEAD" : "BASE") : r.revision(),null);
        case BLAME -> { a.add("--xml"); revision(a,r.revisionStart() == null ? "1" : r.revisionStart(),r.revisionEnd() == null ? (repository ? "HEAD" : "BASE") : r.revisionEnd()); }
        case STATUS -> {
            a.add("--xml"); depth(a,r.depth() == null ? "infinity" : r.depth());
            flag(a,r.verbose(),"--verbose"); flag(a,r.showUpdates(),"--show-updates"); flag(a,r.noIgnore(),"--no-ignore");
            // Do not implicitly traverse external working copies.
            a.add("--ignore-externals");
        }
        case INFO, LIST, PROPGET, PROPLIST -> {
            a.add("--xml"); revision(a,r.revision() == null && repository ? "HEAD" : r.revision(),null);
            depth(a,r.depth() == null ? (r.operation() == SvnOperation.LIST ? "immediates" : "empty") : r.depth());
            if (r.operation() == SvnOperation.PROPLIST) flag(a,r.withValues(),"--verbose");
            if (r.operation() == SvnOperation.PROPGET) a.add(r.propertyName());
        }
        case COMMIT -> {
            a.addAll(List.of("--depth","empty","--message",r.message()));
        }
        }
        a.add("--");
        if (repository) {
            a.add(resolved.url() + "@" + r.repositoryPeg());
            return List.copyOf(a);
        }
        List<Path> paths = r.operation() == SvnOperation.COMMIT ? resolved.paths() : List.of(resolved.path());
        for (Path path : paths) {
            Path absolute = path.toAbsolutePath().normalize();
            String target = absolute.startsWith(workingDirectory.toAbsolutePath().normalize())
                    ? workingDirectory.toAbsolutePath().normalize().relativize(absolute).toString() : absolute.toString();
            boolean literalWorkingDiff = r.operation() == SvnOperation.DIFF && r.change() == null && r.revisionFrom() == null;
            a.add((target.isEmpty() ? "." : target) + (literalWorkingDiff ? "" : "@"));
        }
        return List.copyOf(a);
    }
    private static void revision(List<String> a,String from,String to) { if (from != null) a.addAll(List.of("--revision", from + (to == null ? "" : ":" + to))); }
    private static void depth(List<String> a,String depth) { a.addAll(List.of("--depth", depth)); }
    private static void flag(List<String> a,boolean enabled,String flag) { if (enabled) a.add(flag); }
}
