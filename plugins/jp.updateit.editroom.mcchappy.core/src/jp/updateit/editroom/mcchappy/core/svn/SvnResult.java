package jp.updateit.editroom.mcchappy.core.svn;

import java.util.List;
import java.time.Instant;

public sealed interface SvnResult {
    record LogResult(List<LogEntry> entries) implements SvnResult { }
    record LogEntry(long revision, String author, Instant date, String message, List<ChangedPath> changedPaths) { }
    record ChangedPath(char action, String path, String copyFromPath, Long copyFromRevision) { }
    record DiffResult(String unifiedDiff) implements SvnResult { }          // 正規化済み unified diff
    record SummaryResult(List<SummaryItem> items) implements SvnResult { }  // diff --summarize
    record SummaryItem(char kind, boolean propertiesChanged, String path) { }
    record TextResult(String text, boolean binary) implements SvnResult { } // cat / propget
    record InfoResult(List<InfoEntry> entries) implements SvnResult { }
    record InfoEntry(String path, String url, String repositoryRoot, String repositoryUuid, Long revision, // null: not committed yet
                     String nodeKind, Long lastChangedRevision, String lastChangedAuthor, Instant lastChangedDate,
                     String workingCopyRoot) { }
    record StatusResult(List<StatusEntry> entries) implements SvnResult { }
    record StatusEntry(String path, String itemStatus, String propertiesStatus, boolean locked, boolean switched,
                       boolean external, boolean treeConflict, String remoteStatus, Long revision) { }
    record ListResult(List<ListEntry> entries) implements SvnResult { }
    record ListEntry(String path, String kind, Long size, Long revision, String author, Instant date) { }
    record BlameResult(List<BlameLine> lines) implements SvnResult { }
    record BlameLine(int lineNumber, Long revision, String author, String text) { }
    record PropListResult(List<PropEntry> properties) implements SvnResult { }
    record PropEntry(String path, String name, String value) { }
    record CommitResult(long revision, List<String> committedPaths) implements SvnResult { }
}

