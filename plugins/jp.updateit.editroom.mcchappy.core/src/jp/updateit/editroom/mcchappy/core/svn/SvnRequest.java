package jp.updateit.editroom.mcchappy.core.svn;

import java.util.List;
import java.time.Instant;

public record SvnRequest(
        SvnOperation operation,
        String rawPath,            // 検証前のパス文字列（log/diff/...）。commit は null
        List<String> rawPaths,     // commit 用。他は空
        String revision, String revisionStart, String revisionEnd, String revisionFrom, String revisionTo,
        Long change, Integer limit, String depth, String propertyName, String message,
        boolean verbose, boolean stopOnCopy, boolean summarize, boolean ignoreProperties,
        boolean showUpdates, boolean noIgnore, boolean ignoreExternals, boolean withValues,
        Integer startLine, Integer maxLines, String url, String pegRevision) {
    public SvnRequest { rawPaths = List.copyOf(rawPaths); }
    public String repositoryPeg() {
        if (pegRevision != null) return pegRevision;
        String operative = switch (operation) {
            case LOG -> revisionStart;
            case BLAME -> revisionEnd;
            case DIFF -> change == null ? revisionTo : change.toString();
            default -> revision;
        };
        return operative == null ? "HEAD" : operative;
    }
}

