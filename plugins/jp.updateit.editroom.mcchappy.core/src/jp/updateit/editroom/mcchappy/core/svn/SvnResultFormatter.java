package jp.updateit.editroom.mcchappy.core.svn;

import java.util.Comparator;
import java.util.stream.Collectors;
import jp.updateit.editroom.mcchappy.core.svn.SvnResult.*;

/** Stable backend-independent text representation. */
public final class SvnResultFormatter {
    private SvnResultFormatter() { }
    public static String format(SvnResult result) {
        return SvnOutputLimiter.limit(body(result));
    }
    /** Includes the actual resolved request so an empty result can be diagnosed without hidden tool arguments. */
    public static String format(SvnResult result, SvnResolvedRequest resolved, String backend) {
        SvnRequest r = resolved.request();
        String target = r.operation() == SvnOperation.COMMIT
                ? resolved.paths().stream().map(p -> path(p.toString())).collect(Collectors.joining(", "))
                : r.url() != null ? (resolved.url() == null ? r.url() : resolved.url()) : path(resolved.path().toString());
        String condition = switch (r.operation()) {
            case LOG -> "Revision range: " + fallback(r.revisionStart(), "HEAD") + ":" + fallback(r.revisionEnd(), "1")
                    + " | limit=" + r.limit() + " | stopOnCopy=" + r.stopOnCopy();
            case DIFF -> "Comparison: " + (r.change() != null ? "change " + r.change()
                    : fallback(r.revisionFrom(), "BASE") + " -> " + fallback(r.revisionTo(), "WORKING (saved files on disk)"))
                    + " | summarize=" + r.summarize() + " | ignoreProperties=" + r.ignoreProperties();
            case CAT -> "Revision: " + fallback(r.revision(), r.url() == null ? "BASE" : "HEAD") + lines(r);
            case BLAME -> "Revision range: " + fallback(r.revisionStart(), "1") + ":" + fallback(r.revisionEnd(), r.url() == null ? "BASE" : "HEAD") + lines(r);
            case STATUS -> "Depth: " + fallback(r.depth(), "infinity") + " | verbose=" + r.verbose()
                    + " | showUpdates=" + r.showUpdates() + " | ignoreExternals=true";
            case INFO, LIST, PROPGET, PROPLIST -> "Revision: " + fallback(r.revision(), r.url() != null || r.operation() == SvnOperation.LIST ? "HEAD" : "WORKING")
                    + " | depth=" + fallback(r.depth(), r.operation() == SvnOperation.LIST ? "immediates" : "empty")
                    + (r.operation() == SvnOperation.PROPGET ? " | property=" + r.propertyName() : "");
            case COMMIT -> "Explicit file targets only";
        };
        return SvnOutputLimiter.limit("SVN " + r.operation().toolName() + " | backend=" + backend
                + "\nTarget: " + target + (r.url() == null ? "" : "\nLocal anchor: " + path(resolved.path().toString()) + "\nPeg revision: " + r.repositoryPeg())
                + "\n" + condition + "\n\n" + body(result));
    }
    private static String lines(SvnRequest r) { return " | startLine=" + r.startLine() + " | maxLines=" + r.maxLines(); }
    private static String fallback(String value, String fallback) { return value == null ? fallback : value; }
    private static String body(SvnResult result) {
        String output = switch(result) {
        case LogResult r -> r.entries().stream().map(e->"r"+e.revision()+" | "+value(e.author())+" | "+value(e.date())+"\n"
                +e.changedPaths().stream().sorted(Comparator.comparing(ChangedPath::path)).map(p->"  "+p.action()+" "+path(p.path())+(p.copyFromPath()==null?"":" (from "+path(p.copyFromPath())+":"+p.copyFromRevision()+")")+"\n").collect(Collectors.joining())+value(e.message())).collect(Collectors.joining("\n\n"));
        case DiffResult r -> r.unifiedDiff().replace("\r\n","\n");
        case TextResult r -> r.binary()?"[Binary content]":r.text();
        case InfoResult r -> r.entries().stream().sorted(Comparator.comparing(InfoEntry::path)).map(e->path(e.path())+" | "+(e.revision()==null?"not committed":"r"+e.revision())+" | "+e.nodeKind()+"\nURL: "+value(e.url())+"\nRepository: "+value(e.repositoryRoot())+"\nUUID: "+value(e.repositoryUuid())).collect(Collectors.joining("\n"));
        case StatusResult r -> r.entries().stream().sorted(Comparator.comparing(StatusEntry::path)).map(e->e.itemStatus()+" | "+value(e.propertiesStatus())+" | "+path(e.path())+" | r"+value(e.revision())+" | remote="+value(e.remoteStatus())).collect(Collectors.joining("\n"));
        case ListResult r -> r.entries().stream().sorted(Comparator.comparing(ListEntry::path)).map(e->path(e.path())+("dir".equals(e.kind())?"/":"")+" | r"+value(e.revision())+" | "+value(e.author())+" | "+value(e.date())+" | "+value(e.size())).collect(Collectors.joining("\n"));
        case BlameResult r -> r.lines().stream().sorted(Comparator.comparingInt(BlameLine::lineNumber)).map(e->e.lineNumber()+" | r"+value(e.revision())+" | "+value(e.author())+" | "+value(e.text())).collect(Collectors.joining("\n"));
        case PropListResult r -> r.properties().stream().sorted(Comparator.comparing(PropEntry::path).thenComparing(PropEntry::name)).map(e->path(e.path())+" | "+e.name()+" = "+value(e.value())).collect(Collectors.joining("\n"));
        case SummaryResult r -> r.items().stream().sorted(Comparator.comparing(SummaryItem::path)).map(e->e.kind()+" "+(e.propertiesChanged()?"M":" ")+" "+path(e.path())).collect(Collectors.joining("\n"));
        case CommitResult r -> "Committed revision "+r.revision()+"\n"+String.join("\n",r.committedPaths());
        };
        if (!output.isEmpty()) return output;
        return switch (result) {
            case DiffResult ignored -> "No differences found for the requested comparison.";
            case SummaryResult ignored -> "No differences found for the requested revision range (0 summary entries).";
            case LogResult ignored -> "No log entries returned for the requested target and revision range (0 entries).";
            case StatusResult ignored -> "No status entries returned (0 entries). With verbose=false, a clean target may have no entries.";
            case InfoResult ignored -> "No SVN information returned (0 entries).";
            case ListResult ignored -> "No directory entries returned at the requested depth (0 entries).";
            case BlameResult ignored -> "No annotated lines returned for the requested line range (0 lines).";
            case PropListResult ignored -> "No properties returned for the requested target/name (0 properties).";
            case TextResult ignored -> "No text returned for the requested revision and line range (empty content or range beyond end of file).";
            case CommitResult ignored -> throw new IllegalStateException("Commit result must contain a revision");
        };
    }
    private static String value(Object v) { return v==null?"":v.toString(); }
    private static String path(String p) { return value(p).replace('\\','/'); }
}
