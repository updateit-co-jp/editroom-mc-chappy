package jp.updateit.editroom.mcchappy.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.*;
import org.tigris.subversion.subclipse.core.SVNProviderPlugin;
import org.tigris.subversion.svnclientadapter.SVNUrl;
import jp.updateit.editroom.mcchappy.core.svn.*;
import jp.updateit.editroom.mcchappy.svn.cli.SvnCliPlugin;

/** Real service selection + activator + bridge, with an isolated OSGi/Subclipse API fixture. */
public final class SvnBackendAvailabilityTestMain {
    private SvnBackendAvailabilityTestMain() { }
    public static void main(String[] args) throws Exception {
        require(!SvnBackendSupport.availability("subclipse").available(), "missing feature accepted");
        Bundle runtime = new Bundle();
        SvnCliPlugin plugin = new SvnCliPlugin();
        runtime.startAction = () -> plugin.start(runtime.getBundleContext());
        Platform.bundles.put("jp.updateit.editroom.mcchappy.svn.cli", runtime);
        var missing = SvnBackendSupport.availability("subclipse");
        require(!missing.available() && missing.reason().contains("Subclipse is not installed"), "missing Subclipse diagnostic");
        require(runtime.getBundleContext().services.size() == 2, "both backends must be delivered and registered");
        Platform.bundles.put("org.tigris.subversion.subclipse.core", new Bundle());
        SVNProviderPlugin.client = new Object();
        require(!SvnBackendSupport.availability("subclipse").available(), "unapproved connector accepted");
        JhlClientAdapter adapter = new JhlClientAdapter(); SVNProviderPlugin.client = adapter;
        require(SvnBackendSupport.availability("subclipse").available(), "installed JavaHL not detected");
        var resolved = new SvnResolvedRequest(SvnRequestParser.parse("log", Map.of("path", "a.txt")), Path.of("a.txt"), List.of());
        var context = context(() -> false);
        var log = (SvnResult.LogResult) SvnBackendSupport.execute("subclipse", resolved, context);
        require(log.entries().size() == 1 && log.entries().getFirst().revision() == 7, "Subclipse log through actual service selector");
        require(adapter.calls.get() == 1 && adapter.limit == 20 && adapter.start.toString().equals("HEAD"), "log argument mapping");
        require(SVNProviderPlugin.returned.get() == 4, "pooled clients must always be returned");
        Path workspace = java.nio.file.Files.createTempDirectory("subclipse-api-test-").toRealPath();
        try {
            java.nio.file.Files.createDirectory(workspace.resolve(".svn"));
            Path target = java.nio.file.Files.writeString(workspace.resolve("日本語 a@b.txt"), "new\n");
            for (String operation : List.of("cat", "info", "status", "list", "blame", "propget", "proplist", "diff")) {
                Map<String, Object> input = new HashMap<>(); input.put("path", target.toString());
                if (operation.equals("propget")) input.put("name", "test:property");
                var request = new SvnResolvedRequest(SvnRequestParser.parse(operation, input), target, List.of());
                var result = SvnBackendSupport.execute("subclipse", request, context);
                require(result != null, operation + " returned no result");
                if (result instanceof SvnResult.InfoResult info) require(info.entries().getFirst().workingCopyRoot().equals(workspace.toString()), "working-copy identity");
                if (result instanceof SvnResult.DiffResult diff) require(diff.unifiedDiff().contains("-old") && diff.unifiedDiff().contains("+new")
                        && diff.unifiedDiff().contains("Property changes on:"), "internal file/property diff");
            }
            var summaryRequest = new SvnResolvedRequest(SvnRequestParser.parse("diff", Map.of("path", target.toString(), "summarize", true,
                    "revisionFrom", "1", "revisionTo", "2")), target, List.of());
            var summary = (SvnResult.SummaryResult) SvnBackendSupport.execute("subclipse", summaryRequest, context);
            require(summary.items().size() == 1 && summary.items().getFirst().kind() == 'M', "summary mapping");
            for (String operation : List.of("log", "cat", "info", "list", "blame", "propget", "proplist", "diff")) {
                Map<String,Object> input = new HashMap<>(); input.put("path", target.toString());
                input.put("url", operation.equals("log") ? "^/" : List.of("diff", "list", "info").contains(operation) ? "^/trunk" : "^/trunk/a.txt");
                switch (operation) {
                    case "log" -> { input.put("revisionStart", "7"); input.put("revisionEnd", "7"); input.put("verbose", true); }
                    case "diff" -> input.put("change", 7);
                    case "blame" -> input.put("revisionEnd", "7");
                    default -> input.put("revision", "7");
                }
                if (operation.equals("propget")) input.put("name", "test:property");
                if (operation.equals("info")) input.put("depth", "infinity");
                if (operation.equals("proplist")) input.put("withValues", true);
                var remoteResult = SvnBackendSupport.execute("subclipse", new SvnResolvedRequest(SvnRequestParser.parse(operation, input), target, List.of()), context);
                require(remoteResult != null, "repository " + operation);
                if (remoteResult instanceof SvnResult.LogResult logs) require(logs.entries().getFirst().changedPaths().size() == 1
                        && adapter.lastUrl.equals("file:///repo/") && adapter.lastPeg.equals("7"), "URL log and peg mapping");
                if (remoteResult instanceof SvnResult.TextResult text) require(text.text().equals("after\n"), "URL cat must not read the local file");
                if (remoteResult instanceof SvnResult.DiffResult patch) require(patch.unifiedDiff().contains("-before") && patch.unifiedDiff().contains("+after")
                        && patch.unifiedDiff().contains("file:///repo/trunk/a.txt"), "repository directory patch generated internally");
                if (remoteResult instanceof SvnResult.InfoResult metadata) require(metadata.entries().size() == 2 && metadata.entries().stream().allMatch(e -> e.workingCopyRoot() == null), "remote metadata is not local identity");
            }
            try {
                SvnBackendSupport.execute("subclipse", new SvnResolvedRequest(SvnRequestParser.parse("log", Map.of("path", target.toString(), "url", "file:///other-repo")), target, List.of()), context);
                throw new AssertionError("Subclipse read another repository");
            } catch (SvnToolException expected) { require(expected.getMessage().contains("repository"), "remote root guard diagnostic"); }
            Path link = workspace.resolve("link.txt");
            boolean linksSupported;
            try { java.nio.file.Files.createSymbolicLink(link, target); linksSupported = true; }
            catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable) { linksSupported = false; }
            if (linksSupported) {
                var linked = new SvnResolvedRequest(SvnRequestParser.parse("diff", Map.of("path", link.toString())), link, List.of());
                try { SvnBackendSupport.execute("subclipse", linked, context); throw new AssertionError("Java diff followed symbolic link"); }
                catch (SvnToolException expected) { require(expected.getMessage().contains("symbolic links"), "symlink rejection reason"); }
            }
        } finally {
            try (var paths = java.nio.file.Files.walk(workspace)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(p);
            }
        }
        require(runtime.getBundleContext().gets.get() == runtime.getBundleContext().ungets.get(), "OSGi services leaked");
        adapter.block = true; AtomicBoolean cancelled = new AtomicBoolean();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.submit(() -> SvnBackendSupport.execute("subclipse", resolved, context(cancelled::get)));
            require(adapter.started.await(2, TimeUnit.SECONDS), "Subclipse call did not start");
            cancelled.set(true);
            try { pending.get(3, TimeUnit.SECONDS); throw new AssertionError("cancelled read returned success"); }
            catch (ExecutionException expected) { require(expected.getCause() instanceof SvnToolException, "cancel error type"); }
            require(adapter.cancelled.get() == 1, "native operation not cancelled");
        }
        plugin.stop(runtime.getBundleContext());
        require(runtime.getBundleContext().services.isEmpty(), "services leaked on stop");
        System.out.println("SVN BACKEND DETECTION / SUBCLIPSE READ API MAPPING / CANCELLATION / SERVICE LIFECYCLE TESTS PASSED");
    }
    private static SvnExecutionContext context(java.util.function.BooleanSupplier cancelled) {
        return new SvnExecutionContext(cancelled, Instant.now().plusSeconds(10), (server, realm) -> null, p -> StandardCharsets.UTF_8);
    }
    public interface LogRow {
        Revision getRevision(); String getAuthor(); Date getDate(); String getMessage();
        default ChangedPath[] getChangedPaths() { return new ChangedPath[] {new ChangedPath()}; }
    }
    public static final class ChangedPath {
        public char getAction() { return 'M'; } public String getPath() { return "/trunk/a.txt"; }
        public String getCopySrcPath() { return null; } public Revision getCopySrcRevision() { return null; }
    }
    private static final class Entry implements LogRow {
        @Override public Revision getRevision() { return new Revision(); }
        @Override public String getAuthor() { return "user"; }
        @Override public Date getDate() { return Date.from(Instant.EPOCH); }
        @Override public String getMessage() { return "message"; }
    }
    public static final class Revision { public long getNumber() { return 7; } }
    public static final class JhlClientAdapter {
        final AtomicInteger calls = new AtomicInteger(), cancelled = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1), stopped = new CountDownLatch(1);
        boolean block; Object start; long limit; String lastUrl, lastPeg;
        public LogRow[] getLogMessages(SVNUrl url, Object peg, Object startRevision, Object endRevision, boolean stopOnCopy, boolean verbose, long max) {
            calls.incrementAndGet(); lastUrl = url.toString(); lastPeg = peg.toString(); start = startRevision; limit = max;
            return new LogRow[] {new Entry()};
        }
        public java.io.InputStream getContent(SVNUrl url, Object revision, Object peg) {
            lastUrl = url.toString(); lastPeg = peg.toString();
            return new java.io.ByteArrayInputStream((revision.toString().equals("7") ? "after\n" : "before\n").getBytes(StandardCharsets.UTF_8));
        }
        public Info getInfo(SVNUrl url, Object revision, Object peg) { return new Info(null, url.toString()); }
        public DirectoryEntry[] getList(SVNUrl url, Object revision, Object peg, boolean recurse) { return new DirectoryEntry[] {new DirectoryEntry()}; }
        public Property[] getProperties(SVNUrl url, Object revision, Object peg, boolean recurse) {
            return new Property[] {new Property(null, revision.toString().equals("7") ? "after" : "before", url)};
        }
        public Annotations annotate(SVNUrl url, Object start, Object end, Object peg, boolean ignoreMimeType, boolean merged) { return new Annotations(); }
        public Summary[] diffSummarize(SVNUrl url, Object peg, Object start, Object end, int depth, boolean ignoreAncestry) {
            if (depth != 5) throw new AssertionError("wrong repository diff depth");
            return new Summary[] {new Summary()};
        }
        public LogRow[] getLogMessages(java.io.File path, Object startRevision, Object endRevision, boolean stopOnCopy, boolean verbose, long max) throws InterruptedException {
            calls.incrementAndGet(); start = startRevision; limit = max;
            if (block) { started.countDown(); stopped.await(3, TimeUnit.SECONDS); }
            return new LogRow[] {new Entry()};
        }
        public void cancelOperation() { cancelled.incrementAndGet(); stopped.countDown(); }
        public java.io.InputStream getContent(java.io.File file, Object revision) { return new java.io.ByteArrayInputStream("old\n".getBytes(StandardCharsets.UTF_8)); }
        public Info getInfo(java.io.File file) { return new Info(file); }
        public Info[] getInfo(java.io.File file, boolean descend) { return new Info[] {new Info(file)}; }
        public Status[] getStatus(java.io.File file, boolean descend, boolean verbose, boolean updates, boolean ignoreExternals, boolean noIgnore, Object callback) {
            if (!ignoreExternals) throw new AssertionError("externals were not excluded");
            return new Status[] {new Status(file)};
        }
        public DirectoryEntry[] getList(java.io.File file, Object revision, Object peg, boolean recurse) { return new DirectoryEntry[] {new DirectoryEntry()}; }
        public Property[] getProperties(java.io.File file, boolean descend) { return new Property[] {new Property(file, "after")}; }
        public Property[] getProperties(String url, Object revision, Object peg, boolean recurse) { return new Property[] {new Property(null, "before")}; }
        public Annotations annotate(java.io.File file, Object start, Object end) { return new Annotations(); }
        public Summary[] diffSummarize(String url, Object peg, Object start, Object end, int depth, boolean ignoreAncestry) {
            if (depth != 5) throw new AssertionError("wrong Subclipse depth constant");
            return new Summary[] {new Summary()};
        }
    }
    public static final class Info {
        private final java.io.File file; private final String url;
        Info(java.io.File file) { this(file, "file:///repo/branches/V2/a.txt"); }
        Info(java.io.File file, String url) { this.file = file; this.url = url; }
        public java.io.File getFile() { return file; } public String getUrl() { return url; }
        public String getUrlString() { return getUrl(); } public String getRepository() { return "file:///repo"; }
        public String getUuid() { return "uuid"; } public String getNodeKind() { return url.endsWith(".txt") ? "file" : "dir"; }
        public Revision getRevision() { return new Revision(); } public Revision getLastChangedRevision() { return new Revision(); }
        public String getLastCommitAuthor() { return "user"; } public Date getLastChangedDate() { return Date.from(Instant.EPOCH); }
    }
    public static final class Status {
        private final java.io.File file; Status(java.io.File file) { this.file = file; }
        public java.io.File getFile() { return file; } public String getTextStatus() { return "modified"; }
        public String getPropStatus() { return "normal"; } public String getRepositoryTextStatus() { return "none"; }
        public String getNodeKind() { return "file"; } public Revision getRevision() { return new Revision(); }
        public boolean isWcLocked() { return false; } public boolean isSwitched() { return false; }
        public boolean isFileExternal() { return false; } public boolean hasTreeConflict() { return false; }
    }
    public static final class DirectoryEntry {
        public String getPath() { return "a.txt"; } public String getNodeKind() { return "file"; }
        public long getSize() { return 4; } public Revision getLastChangedRevision() { return new Revision(); }
        public String getLastCommitAuthor() { return "user"; } public Date getLastChangedDate() { return Date.from(Instant.EPOCH); }
    }
    public static final class Property {
        private final java.io.File file; private final String value; private final SVNUrl url;
        Property(java.io.File file, String value) { this(file, value, null); }
        Property(java.io.File file, String value, SVNUrl url) { this.file = file; this.value = value; this.url = url; }
        public SVNUrl getUrl() { return url; }
        public java.io.File getFile() { return file; } public String getName() { return "test:property"; } public String getValue() { return value; }
    }
    public static final class Annotations {
        public int numberOfLines() { return 1; } public long getRevision(int line) { return 7; }
        public String getAuthor(int line) { return "user"; } public String getLine(int line) { return "old"; }
    }
    public static final class Summary {
        public String getDiffKind() { return "modified"; } public boolean propsChanged() { return true; } public String getPath() { return "a.txt"; }
    }
    private static void require(boolean value, String label) { if (!value) throw new AssertionError(label); }
}
