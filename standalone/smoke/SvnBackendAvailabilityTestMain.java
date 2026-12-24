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
        require(!missing.available() && missing.reason().contains("Neither editroom-subclipse nor Subclipse is installed"), "missing Subclipse diagnostic");
        require(runtime.getBundleContext().services.size() == 2, "both backends must be delivered and registered");
        Platform.bundles.put("org.tigris.subversion.subclipse.core", new Bundle());
        SVNProviderPlugin.client = new Object();
        require(!SvnBackendSupport.availability("subclipse").available(), "unapproved connector accepted");
        JhlClientAdapter adapter = new JhlClientAdapter(); SVNProviderPlugin.client = adapter;
        require(SvnBackendSupport.availability("subclipse").available(), "installed JavaHL not detected");
        var resolved = new SvnResolvedRequest(SvnRequestParser.parse("log", Map.of("path", "a.txt")), Path.of("a.txt"), List.of());
        var context = context(() -> false);
        var execution = SvnBackendSupport.executeWithLabel("subclipse", resolved, context);
        require(execution.label().equals("Subclipse"), "original result label");
        var log = (SvnResult.LogResult) execution.result();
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
            for (boolean checked : List.of(false, true)) {
                var st = ((SvnResult.StatusResult) run("status", Map.of("path", target.toString(), "showUpdates", checked), target, context)).entries().getFirst();
                require(st.itemStatus().equals("modified") && st.propertiesStatus().equals("none") && st.remoteStatus()==null,
                        "absent property and remote status are not unversioned");
            }
            Path unknown = java.nio.file.Files.writeString(workspace.resolve("untracked.txt"),"local only");
            var st = ((SvnResult.StatusResult) run("status",Map.of("path",unknown.toString()),unknown,context)).entries().getFirst();
            require("unversioned".equals(st.itemStatus()),"retain the actual unversioned status of an unmanaged target");
            for(String op : List.of("info","diff")) {
                try { run(op, Map.of("path",unknown.toString()), unknown, context); throw new AssertionError(op+" accepted unmanaged file"); }
                catch(SvnToolException expected) { require(expected.getMessage().contains("version control"), "unmanaged node misdiagnosed: "+expected); }
            }
            Path victim = workspace.resolve("victim.txt");
            require("none".equals(((SvnResult.InfoResult) run("info", Map.of("path", victim.toString()), victim, context)).entries().getFirst().nodeKind()),
                    "a tree conflict victim must not be reported as unmanaged");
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
            var history = (SvnResult.DiffResult) run("diff", Map.of("path", target.toString(), "url", "^/moved",
                    "pegRevision", "4", "revisionFrom", "1", "revisionTo", "2"), target, context);
            require(history.unifiedDiff().contains("-real-1") && history.unifiedDiff().contains("+real-2")
                    && history.unifiedDiff().contains("real-prop-2") && !history.unifiedDiff().contains("unrelated"),
                    "the previous owner of a reused directory URL must never supply content or properties");
            var oldProperties = (SvnResult.PropListResult) run("proplist", Map.of("path", target.toString(), "url", "^/moved",
                    "pegRevision","4","revision","2","depth","files","withValues",true), target, context);
            require(oldProperties.properties().size() == 1 && oldProperties.properties().getFirst().value().equals("real-prop-2"),
                    "historical child URL must be resolved at its operative revision");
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
        checkDirectories(context);
        checkMissing(context);
        checkUncommitted(context);
        checkEmptyAndBinary(context);
        checkByteDiff(context);
        checkEditroomSubclipse(resolved, context);
        checkBlameCharset(context);
        checkCommitResultAfterBundleRemoval(runtime, context);
        plugin.stop(runtime.getBundleContext());
        require(runtime.getBundleContext().services.isEmpty(), "services leaked on stop");
        System.out.println("SVN BACKEND DETECTION / SUBCLIPSE READ API MAPPING / CANCELLATION / SERVICE LIFECYCLE TESTS PASSED");
    }
    /** The real adapter names a directory "directory", not "dir" as svn --xml does. */
    private static void checkDirectories(SvnExecutionContext context) throws Exception {
        JhlClientAdapter adapter = new JhlClientAdapter(); SVNProviderPlugin.client = adapter;
        Path workspace = java.nio.file.Files.createTempDirectory("subclipse-directory-test-").toRealPath();
        try {
            java.nio.file.Files.createDirectory(workspace.resolve(".svn"));
            Path sub = java.nio.file.Files.createDirectory(workspace.resolve("sub"));
            Path top = java.nio.file.Files.writeString(workspace.resolve("top.txt"), "new\n");
            Path nested = java.nio.file.Files.writeString(sub.resolve("nested.txt"), "new\n");
            adapter.changed = List.of();
            require(directoryDiff(workspace, context).isEmpty(), "unchanged directory must have an empty diff");
            adapter.changed = List.of(top.toFile(), sub.toFile(), nested.toFile());
            String patch = directoryDiff(workspace, context);
            for (Path file : List.of(top, nested)) require(patch.contains("--- " + file + "\n") && patch.contains("-old\n+new\n"),
                    "directory diff must contain " + file + ": " + patch);
            require(!patch.contains("--- " + sub + "\n") && patch.contains("Property changes on: " + sub + "\n"),
                    "a changed subdirectory has properties but no text: " + patch);
            adapter.changed = List.of(nested.toFile());
            require(directoryDiff(sub, context).contains("--- " + nested + "\n"), "diff of a subdirectory");
            // Status names only the deleted directory; its files appear in a verbose status of it.
            java.io.File gone = workspace.resolve("gone").toFile(), goneFile = new java.io.File(gone, "x.txt");
            adapter.deleted = List.of(gone, goneFile);
            adapter.changed = List.of(gone);
            for (Path target : List.of(workspace, gone.toPath())) require(directoryDiff(target, context).contains("--- " + goneFile + "\n+++ " + goneFile
                    + "\n@@ -1,1 +0,0 @@\n-old\n"), "files of a deleted directory, target " + target);
            adapter.deleted = List.of();
            adapter.changed = List.of(top.toFile(), sub.toFile());
            var status = (SvnResult.StatusResult) run("status", Map.of("path", workspace.toString(), "depth", "files"), workspace, context);
            require(status.entries().stream().map(SvnResult.StatusEntry::path).toList().equals(List.of(top.toString())),
                    "depth files must leave directories out: " + status);
            var info = (SvnResult.InfoResult) run("info", Map.of("path", workspace.toString()), workspace, context);
            require(info.entries().getFirst().nodeKind().equals("dir"), "both backends must name a directory alike: " + info);
            adapter.listed = List.of(new DirectoryEntry("a.txt", "file"), new DirectoryEntry("folder", "directory"));
            var all = (SvnResult.ListResult) run("list", Map.of("path", workspace.toString()), workspace, context);
            require(all.entries().stream().map(SvnResult.ListEntry::kind).toList().equals(List.of("file", "dir")), "list kinds: " + all);
            var files = (SvnResult.ListResult) run("list", Map.of("path", workspace.toString(), "depth", "files"), workspace, context);
            require(files.entries().size() == 1, "list depth files must leave directories out: " + files);
        } finally {
            try (var paths = java.nio.file.Files.walk(workspace)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(p);
            }
        }
        System.out.println("PASS SVN directory diff, status, info and list with the adapter's real node kind");
    }
    private static void checkMissing(SvnExecutionContext context) throws Exception {
        JhlClientAdapter adapter = new JhlClientAdapter();
        SVNProviderPlugin.client = adapter;
        Path workspace = java.nio.file.Files.createTempDirectory("svn-missing-diff-").toRealPath();
        try {
            Path missing = workspace.resolve("missing.txt"), deleted = workspace.resolve("scheduled.txt");
            adapter.changed = List.of(missing.toFile(), deleted.toFile());
            adapter.missing = Set.of(missing.toFile());
            adapter.schedules = Map.of(deleted.toFile(), "delete");
            require(directoryDiff(missing, context).isEmpty(), "missing path must not look like scheduled deletion");
            String all = directoryDiff(workspace, context);
            require(!all.contains(missing.toString()) && all.contains("Deleted: " + deleted), "missing vs deleted folder diff: " + all);
            require(directoryDiff(deleted, context).contains("Deleted: " + deleted), "scheduled deletion must remain visible");
            var historical = (SvnResult.DiffResult) run("diff", Map.of("path", missing.toString(), "revisionFrom", "6",
                    "revisionTo", "7"), missing, context);
            require(historical != null, "missing working file must not block historical diff");
        } finally {
            java.nio.file.Files.deleteIfExists(workspace);
        }
    }
    /** Added, copied and replaced items, with the answers recorded from the real JavaHL adapter. */
    private static void checkUncommitted(SvnExecutionContext context) throws Exception {
        JhlClientAdapter adapter = new JhlClientAdapter(); SVNProviderPlugin.client = adapter;
        Path workspace = java.nio.file.Files.createTempDirectory("subclipse-added-test-").toRealPath();
        try {
            java.nio.file.Files.createDirectory(workspace.resolve(".svn"));
            Path folder = java.nio.file.Files.createDirectory(workspace.resolve("copied folder"));
            Path added = java.nio.file.Files.writeString(workspace.resolve("added.txt"), "new\n");
            Path copied = java.nio.file.Files.writeString(workspace.resolve("copied.txt"), "new\n");
            Path replaced = java.nio.file.Files.writeString(workspace.resolve("replaced.txt"), "new\n");
            Path child = java.nio.file.Files.writeString(folder.resolve("child.txt"), "new\n");
            adapter.schedules = Map.of(added.toFile(), "add", copied.toFile(), "add", replaced.toFile(), "replace", folder.toFile(), "add");
            adapter.copySources = Map.of(copied.toFile(), "file:///repo/trunk/source.txt", folder.toFile(), "file:///repo/trunk/source%20folder");
            adapter.changed = List.of(folder.toFile(), child.toFile(), added.toFile(), copied.toFile(), replaced.toFile());

            var info = ((SvnResult.InfoResult) run("info", Map.of("path", added.toString()), added, context));
            Long revision = info.entries().getFirst().revision();
            require(revision == null && info.entries().getFirst().workingCopyRoot().equals(workspace.toString()),
                    "an added file has an identity but no revision: " + info);
            require(SvnResultFormatter.format(info).contains(" | not committed | file"), "text for a missing revision: " + SvnResultFormatter.format(info));

            String addedPatch = directoryDiff(added, context), replacedPatch = directoryDiff(replaced, context);
            require(addedPatch.contains("@@ -0,0 +1,1 @@\n+new\n") && addedPatch.contains("Added: test:property"), "added file diff: " + addedPatch);
            require(replacedPatch.startsWith("Replaced; ") && replacedPatch.contains("+new\n"), "replaced file diff: " + replacedPatch);
            require(directoryDiff(copied, context).contains("-content of file:///repo/trunk/source.txt@4\n+new\n"),
                    "a copied file is compared with its source: " + directoryDiff(copied, context));
            require(directoryDiff(child, context).contains("-content of file:///repo/trunk/source%20folder/child.txt@4\n+new\n"),
                    "a file in a copied folder is compared with its source: " + directoryDiff(child, context));
            String all = directoryDiff(workspace, context);
            for (Path file : List.of(added, copied, replaced, child)) require(all.contains("--- " + file + "\n"), "directory diff must contain " + file);

            var scope = new jp.updateit.editroom.mcchappy.core.ProjectScope(workspace,
                    List.of(new jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot("P", workspace)), true);
            SvnCommitGuard.validate(scope, List.of(added), (request, c) -> SvnBackendSupport.execute("subclipse", request, c), context);

            require(((SvnResult.DiffResult) run("diff", Map.of("path", added.toString(), "url", "^/trunk/a.txt", "change", 7), added, context))
                    .unifiedDiff().contains("+after"), "an added file can still locate its repository");
            try { run("info", Map.of("path", added.toString(), "revision", "BASE"), added, context); throw new AssertionError("BASE of an added file"); }
            catch (SvnToolException expected) { require(expected.getMessage().contains("not been committed"), "clear reason: " + expected.getMessage()); }
        } finally {
            try (var paths = java.nio.file.Files.walk(workspace)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(p);
            }
        }
        System.out.println("PASS SVN info, diff and commit check of added, copied and replaced items");
    }
    private static void checkEmptyAndBinary(SvnExecutionContext context) throws Exception {
        JhlClientAdapter adapter = new JhlClientAdapter(); SVNProviderPlugin.client = adapter;
        Path dir = java.nio.file.Files.createTempDirectory("svn-mixed-diff-").toRealPath();
        try {
            Path added=java.nio.file.Files.createFile(dir.resolve("new.txt")), removed=dir.resolve("gone.txt"),
                    text=java.nio.file.Files.writeString(dir.resolve("edited.txt"),"CHANGED\n"),
                    binary=java.nio.file.Files.write(dir.resolve("binary.txt"),new byte[]{0,1});
            adapter.schedules=Map.of(added.toFile(),"add",removed.toFile(),"delete");
            require(directoryDiff(added,context).contains("Added: "+added), "show empty additions");
            require(directoryDiff(removed,context).contains("Deleted: "+removed), "show empty deletions");
            for (var order:List.of(List.of(binary,text,added,removed),List.of(removed,added,text,binary))) {
                adapter.changed=order.stream().map(Path::toFile).toList();
                String patch=directoryDiff(dir,context);
                require(patch.contains("Added: "+added) && patch.contains("Deleted: "+removed)
                        && patch.contains("Binary content differs: "+binary) && patch.contains("+CHANGED")
                        && patch.contains("Property changes on: "+binary),"mixed directory diff: "+patch);
            }
            for(String kind:List.of("added","deleted")) {
                adapter.emptyHistoryKind = kind;
                var change=(SvnResult.DiffResult)run("diff",Map.of("path",text.toString(),"url","^/trunk","change",7),text,context);
                require(change.unifiedDiff().contains((kind.equals("added")?"Added: ":"Deleted: ")+"file:///repo/trunk/a.txt")
                        && !change.unifiedDiff().contains("@@"),"empty history preserves direction without synthetic text hunks");
                adapter.oneSidedProperty = new Property(null, kind.equals("added") ? "after" : "before");
                String prefix = kind.equals("added") ? "Added: " : "Deleted: ";
                for (String path : List.of("a.txt", "folder")) {
                    adapter.summaryPath = path;
                    String patch = ((SvnResult.DiffResult)run("diff",Map.of("path",text.toString(),"url","^/trunk","change",7),text,context)).unifiedDiff();
                    require(patch.contains("Property changes on: file:///repo/trunk/" + path)
                            && patch.contains(prefix + "test:property")
                            && patch.contains(kind.equals("added") ? "+after" : "-before"), "one-sided property diff: " + patch);
                    String ignored = ((SvnResult.DiffResult)run("diff",Map.of("path",text.toString(),"url","^/trunk","change",7,"ignoreProperties",true),text,context)).unifiedDiff();
                    require(!ignored.contains("Property changes on:"), "ignoreProperties for added/deleted " + path);
                    var summary = (SvnResult.SummaryResult)run("diff",Map.of("path",text.toString(),"url","^/trunk","change",7,"summarize",true),text,context);
                    require(summary.items().size()==1 && !summary.items().getFirst().propertiesChanged(), "CLI summary reports props=none");
                }
                adapter.summaryPath = "a.txt";
                adapter.oneSidedProperty = new Property(null, "");
                String emptyProp = ((SvnResult.DiffResult)run("diff",Map.of("path",text.toString(),"url","^/trunk","change",7),text,context)).unifiedDiff();
                require(emptyProp.contains(prefix + "test:property"), "empty property addition/deletion must not disappear");
                adapter.oneSidedProperty = new Property(null, "x".repeat(SvnOutputLimiter.MAX_RAW_BYTES+1));
                try {
                    run("diff",Map.of("path",text.toString(),"url","^/trunk","change",7),text,context);
                    throw new AssertionError("oversized one-sided property accepted");
                } catch (SvnToolException expected) {
                    require(expected.getMessage().contains("properties exceed the input limit"), "existing property limit");
                }
                adapter.oneSidedProperty = null;
            }
        } finally {
            try(var paths=java.nio.file.Files.walk(dir)) {for(Path p:paths.sorted(Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(p);}
        }
    }
    private static void checkByteDiff(SvnExecutionContext parent) throws Exception {
        JhlClientAdapter adapter = new JhlClientAdapter();
        SVNProviderPlugin.client = adapter;
        Path file = java.nio.file.Files.createTempFile("svn-byte-diff-", ".txt").toRealPath();
        try {
            byte[][] oldBytes = {{(byte) 0x82, (byte) 0xa0}, {(byte) 0xed, 0x40}};
            byte[][] newBytes = {{(byte) 0x82, (byte) 0xa2}, {(byte) 0xfa, 0x5c}};
            String[] encodings = {"UTF-8", "windows-31j"};
            String[] diagnostics = {"cannot decode both sides as UTF-8", "decoded text is identical"};
            for (int i = 0; i < oldBytes.length; i++) {
                var charset = java.nio.charset.Charset.forName(encodings[i]);
                var context = new SvnExecutionContext(parent.cancelled(), parent.deadline(), parent.credentials(), path -> charset);
                adapter.baseBytes = oldBytes[i];
                adapter.historyBytes = Map.of("6", oldBytes[i], "7", newBytes[i]);
                java.nio.file.Files.write(file, newBytes[i]);
                for (Map<String,Object> args : List.<Map<String,Object>>of(
                        Map.of("path", file.toString(), "ignoreProperties", true),
                        Map.of("path", file.toString(), "url", "^/trunk/a.txt", "change", 7, "ignoreProperties", true))) {
                    var diff = (SvnResult.DiffResult) run("diff", args, file, context);
                    require(diff.unifiedDiff().contains("Byte content differs; " + diagnostics[i]), "lossy byte diff: " + diff);
                }
                java.nio.file.Files.write(file, oldBytes[i]);
                require(((SvnResult.DiffResult) run("diff", Map.of("path", file.toString(), "ignoreProperties", true),
                        file, context)).unifiedDiff().isEmpty(), "identical undecodable byte content must not imply change");
            }
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }
    private static String directoryDiff(Path target, SvnExecutionContext context) throws Exception {
        return ((SvnResult.DiffResult) run("diff", Map.of("path", target.toString()), target, context)).unifiedDiff();
    }
    private static SvnResult run(String operation, Map<String, Object> input, Path target, SvnExecutionContext context) throws Exception {
        return SvnBackendSupport.execute("subclipse", new SvnResolvedRequest(SvnRequestParser.parse(operation, input), target, List.of()), context);
    }
    private static void checkBlameCharset(SvnExecutionContext parent) throws Exception {
        String id = "jp.updateit.subclipse.core";
        Platform.bundles.put(id, new Bundle());
        ByteAwareJhlClientAdapter adapter = new ByteAwareJhlClientAdapter();
        jp.updateit.subclipse.core.SVNProviderPlugin.client = adapter;
        Path file = java.nio.file.Files.createTempFile("svn-blame-charset-", ".txt").toRealPath();
        try {
            var context = new SvnExecutionContext(parent.cancelled(), parent.deadline(), parent.credentials(),
                    path -> java.nio.charset.Charset.forName("windows-31j"));
            var local = (SvnResult.BlameResult) run("blame", Map.of("path", file.toString()), file, context);
            require(local.lines().getFirst().text().equals("あいう") && local.lines().getFirst().revision() == 7
                    && local.lines().getFirst().author().equals("user"), "use byte-aware blame with line metadata");
            require(adapter.charset.equals("windows-31j") && adapter.anchor.getNumber() == 7 && adapter.end.equals("7"),
                    "pass working-copy revision and charset to byte-aware API");
            adapter.schedules = Map.of(file.toFile(), "add");
            adapter.copySources = Map.of(file.toFile(), "file:///repo/trunk/source.txt");
            run("blame", Map.of("path", file.toString()), file, context);
            require(adapter.anchor.getNumber() == 4 && adapter.end.equals("4"), "copy must use source revision");
            // For a child in an uncommitted directory copy, the URL overload cannot
            // receive a workspace charset. Never pass replacement text as a successful result.
            adapter.schedules = Map.of(file.getParent().toFile(), "add");
            adapter.copySources = Map.of(file.getParent().toFile(), "file:///repo/trunk/source");
            adapter.urlReplacement = true;
            try {
                run("blame", Map.of("path", file.toString()), file, context);
                throw new AssertionError("copied child's undecodable annotation silently succeeded");
            } catch (SvnToolException expected) {
                require(expected.getMessage().contains("workspace charset"), "copied child diagnostic");
            }
            adapter.schedules = Map.of(file.toFile(), "add");
            adapter.copySources = Map.of(file.toFile(), "file:///repo/trunk/source.txt");
            adapter.urlReplacement = false;
            adapter.fail = true;
            try {
                run("blame", Map.of("path", file.toString()), file, context);
                throw new AssertionError("failed byte-aware annotation was silently retried");
            } catch (SvnToolException expected) {
                require(adapter.calls.get() == 3, "no fallback after native failure");
            }
        } finally {
            java.nio.file.Files.deleteIfExists(file);
            Platform.bundles.remove(id);
            jp.updateit.subclipse.core.SVNProviderPlugin.client = null;
        }
    }
    /** editroom-subclipse is used alone and is preferred, but its failure never selects Subclipse silently. */
    private static void checkEditroomSubclipse(SvnResolvedRequest request, SvnExecutionContext context) throws Exception {
        String original = "org.tigris.subversion.subclipse.core", editroom = "jp.updateit.subclipse.core";
        require(SvnBackendSupport.availability("subclipse").reason().startsWith("Subclipse / "), "original Subclipse is named");
        Bundle originalBundle = Platform.bundles.remove(original);
        int originalReturned = SVNProviderPlugin.returned.get();
        Platform.bundles.put(editroom, new Bundle());
        for (boolean both : new boolean[] {false, true}) {
            if (both) Platform.bundles.put(original, originalBundle);
            JhlClientAdapter adapter = new JhlClientAdapter();
            jp.updateit.subclipse.core.SVNProviderPlugin.client = adapter;
            int returned = jp.updateit.subclipse.core.SVNProviderPlugin.returned.get();
            var available = SvnBackendSupport.availability("subclipse");
            require(available.available() && available.reason().startsWith("editroom-subclipse / "),
                    "editroom-subclipse not used, both=" + both + ": " + available);
            var execution = SvnBackendSupport.executeWithLabel("subclipse", request, context);
            var log = (SvnResult.LogResult) execution.result();
            require(log.entries().size() == 1 && adapter.calls.get() == 1, "log through editroom-subclipse, both=" + both);
            require(execution.label().equals("editroom-subclipse"), "result label, both=" + both);
            var cat = new SvnResolvedRequest(SvnRequestParser.parse("cat", Map.of("path", "a.txt")), null, List.of());
            try { SvnBackendSupport.execute("subclipse", cat, context); throw new AssertionError("broken request succeeded"); }
            catch (SvnToolException expected) { require(expected.getMessage().startsWith("editroom-subclipse SVN operation failed"), "operation error names the product"); }
            require(jp.updateit.subclipse.core.SVNProviderPlugin.returned.get() == returned + 5, "editroom-subclipse clients returned");
            jp.updateit.subclipse.core.SVNProviderPlugin.client = new Object();
            var wrongConnector = SvnBackendSupport.availability("subclipse");
            require(!wrongConnector.available() && wrongConnector.reason().startsWith("editroom-subclipse: Select the JavaHL"),
                    "rejected connector error must name editroom-subclipse: " + wrongConnector);
            jp.updateit.subclipse.core.SVNProviderPlugin.client = null;
            var broken = SvnBackendSupport.availability("subclipse");
            require(!broken.available() && broken.reason().startsWith("editroom-subclipse could not initialize JavaHL"),
                    "missing editroom-subclipse connector, both=" + both + ": " + broken);
        }
        require(SVNProviderPlugin.returned.get() == originalReturned, "Subclipse was used although editroom-subclipse is installed");
        Platform.bundles.remove(editroom);
    }
    /** A completed write must keep its selected product even after another service lookup would fail. */
    private static void checkCommitResultAfterBundleRemoval(Bundle runtime, SvnExecutionContext context) throws Exception {
        String runtimeId = "jp.updateit.editroom.mcchappy.svn.cli", editroom = "jp.updateit.subclipse.core";
        Platform.bundles.put(editroom, new Bundle());
        JhlClientAdapter adapter = new JhlClientAdapter();
        adapter.onCommit = () -> {
            Platform.bundles.remove(runtimeId);
            Platform.bundles.remove(editroom);
        };
        jp.updateit.subclipse.core.SVNProviderPlugin.client = adapter;
        try {
            Path target = Path.of("a.txt");
            var commit = new SvnResolvedRequest(SvnRequestParser.parse("commit",
                    Map.of("paths", List.of(target.toString()), "message", "fixture commit")), null, List.of(target));
            int before = runtime.getBundleContext().gets.get();
            var execution = SvnBackendSupport.executeWithLabel("subclipse", commit, context);
            String response = SvnResultFormatter.format(execution.result(), commit, execution.label());
            require(execution.result() instanceof SvnResult.CommitResult result && result.revision() == 8
                    && execution.label().equals("editroom-subclipse") && response.contains("editroom-subclipse"),
                    "successful commit lost its revision or its original backend");
            require(adapter.commits.get() == 1 && runtime.getBundleContext().gets.get() == before + 1,
                    "commit or OSGi service lookup was repeated");
            require(!SvnBackendSupport.availability("subclipse").available(), "a new backend lookup must fail in this fixture");
        } finally {
            Platform.bundles.put(runtimeId, runtime);
            Platform.bundles.remove(editroom);
            jp.updateit.subclipse.core.SVNProviderPlugin.client = null;
        }
        System.out.println("PASS SVN commit result and actual product survive service removal");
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
    public static final class Revision {
        private final long number; Revision() { this(7); } Revision(long number) { this.number = number; }
        public long getNumber() { return number; }
    }
    public static class JhlClientAdapter {
        final AtomicInteger calls = new AtomicInteger(), cancelled = new AtomicInteger(), commits = new AtomicInteger();
        Runnable onCommit;
        byte[] baseBytes; Map<String,byte[]> historyBytes = Map.of();
        /** Rows of a directory status and list; null keeps the single-file fixture. */
        List<java.io.File> changed, deleted = List.of(); List<DirectoryEntry> listed;
        Map<java.io.File, String> schedules = Map.of(), copySources = Map.of();
        Set<java.io.File> missing = Set.of();
        private boolean insideCopy(java.io.File file) {
            for (java.io.File at = file; at != null; at = at.getParentFile()) if (copySources.containsKey(at)) return true;
            return false;
        }
        private Info localInfo(java.io.File file) { return new Info(file, schedules.getOrDefault(file, "normal"), copySources.get(file)); }
        private Status localStatus(java.io.File file) {
            String schedule = schedules.get(file);
            return new Status(file, file.getName().equals("untracked.txt") ? "unversioned" : schedule == null ? file.exists() ? "modified" : missing.contains(file) ? "missing" : "deleted" : schedule.equals("add") ? "added" : schedule.equals("delete") ? "deleted" : "replaced", insideCopy(file));
        }
        public long commit(java.io.File[] files, String message, boolean recurse) {
            commits.incrementAndGet();
            require(files.length == 1 && files[0].getName().equals("a.txt") && message.equals("fixture commit") && !recurse,
                    "commit arguments");
            if (onCommit != null) onCommit.run();
            return 8;
        }
        final CountDownLatch started = new CountDownLatch(1), stopped = new CountDownLatch(1);
        String emptyHistoryKind, summaryPath = "a.txt";
        Property oneSidedProperty;
        boolean block; Object start; long limit; String lastUrl, lastPeg;
        public LogRow[] getLogMessages(SVNUrl url, Object peg, Object startRevision, Object endRevision, boolean stopOnCopy, boolean verbose, long max) {
            calls.incrementAndGet(); lastUrl = url.toString(); lastPeg = peg.toString(); start = startRevision; limit = max;
            return new LogRow[] {new Entry()};
        }
        public java.io.InputStream getContent(SVNUrl url, Object revision, Object peg) {
            if (emptyHistoryKind != null) return java.io.InputStream.nullInputStream();
            if (historyBytes.containsKey(revision.toString())) return new java.io.ByteArrayInputStream(historyBytes.get(revision.toString()));
            lastUrl = url.toString(); lastPeg = peg.toString();
            for(String name : List.of("old","moved")) if(lastUrl.endsWith("/"+name+"/a.txt"))
                return new java.io.ByteArrayInputStream(((name.equals("old")?"real-":"unrelated-")+revision+"\n").getBytes(StandardCharsets.UTF_8));
            if (lastUrl.contains("/source")) return new java.io.ByteArrayInputStream(("content of " + lastUrl + "@" + ((Revision) peg).getNumber() + "\n").getBytes(StandardCharsets.UTF_8));
            return new java.io.ByteArrayInputStream((revision.toString().equals("7") ? "after\n" : "before\n").getBytes(StandardCharsets.UTF_8));
        }
        public Info getInfo(SVNUrl url, Object revision, Object peg) {
            String path = url.toString();
            if (path.endsWith("/moved") && peg.toString().equals("4") && !revision.toString().equals("4"))
                path = path.replace("/moved", "/old");
            if (path.endsWith("/old/a.txt") && peg.toString().equals("4"))
                throw new IllegalStateException("The child no longer exists at the supplied peg");
            return new Info(null, path);
        }
        public DirectoryEntry[] getList(SVNUrl url, Object revision, Object peg, boolean recurse) { return new DirectoryEntry[] {new DirectoryEntry()}; }
        public Property[] getProperties(SVNUrl url, Object revision, Object peg, boolean recurse) {
            if (emptyHistoryKind != null) {
                require(revision.toString().equals(emptyHistoryKind.equals("added") ? "7" : "6"),
                        "must query only the side that exists");
                return oneSidedProperty == null ? new Property[0] : new Property[] {oneSidedProperty};
            }
            if (url.toString().endsWith("/moved") && recurse)
                return new Property[] {new Property(null, "real-prop-"+revision, new SVNUrl("file:///repo/old/a.txt"))};
            if(url.toString().endsWith("/old/a.txt") || url.toString().endsWith("/moved/a.txt"))
                return new Property[] {new Property(null, (url.toString().contains("/old/")?"real-prop-":"unrelated-prop-")+revision, url)};
            return new Property[] {new Property(null, revision.toString().equals("7") ? "after" : "before", url)};
        }
        public Annotations annotate(SVNUrl url, Object start, Object end, Object peg, boolean ignoreMimeType, boolean merged) { return new Annotations(); }
        public Summary[] diffSummarize(SVNUrl url, Object peg, Object start, Object end, int depth, boolean ignoreAncestry) {
            if (depth != 5) throw new AssertionError("wrong repository diff depth");
            return new Summary[] {emptyHistoryKind == null ? new Summary() : new Summary(emptyHistoryKind, false, summaryPath)};
        }
        public LogRow[] getLogMessages(java.io.File path, Object startRevision, Object endRevision, boolean stopOnCopy, boolean verbose, long max) throws InterruptedException {
            calls.incrementAndGet(); start = startRevision; limit = max;
            if (block) { started.countDown(); stopped.await(3, TimeUnit.SECONDS); }
            return new LogRow[] {new Entry()};
        }
        public void cancelOperation() { cancelled.incrementAndGet(); stopped.countDown(); }
        public java.io.InputStream getContent(java.io.File file, Object revision) throws java.io.IOException {
            if ("replace".equals(schedules.get(file))) throw new java.io.IOException("has no pristine version until it is committed");
            if (baseBytes != null) return new java.io.ByteArrayInputStream(baseBytes);
            if (schedules.containsKey(file)) return java.io.InputStream.nullInputStream();
            return new java.io.ByteArrayInputStream("old\n".getBytes(StandardCharsets.UTF_8));
        }
        /** Unlike the overload below this one asks the repository. */
        public Info getInfo(java.io.File file) throws java.io.IOException {
            if (schedules.containsKey(file) || insideCopy(file)) throw new java.io.IOException("Bogus revision information given");
            return localInfo(file);
        }
        public Info[] getInfo(java.io.File file, boolean descend) { return new Info[] {localInfo(file)}; }
        public Status[] getStatus(java.io.File file, boolean descend, boolean verbose, boolean updates, boolean ignoreExternals, boolean noIgnore, Object callback) {
            if (!ignoreExternals) throw new AssertionError("externals were not excluded");
            if (verbose && deleted.contains(file)) return deleted.stream().map(this::localStatus).toArray(Status[]::new);
            return changed == null || file.isFile() || file.getName().endsWith(".txt") ? new Status[] {localStatus(file)} : changed.stream().map(this::localStatus).toArray(Status[]::new);
        }
        public DirectoryEntry[] getList(java.io.File file, Object revision, Object peg, boolean recurse) {
            return listed == null ? new DirectoryEntry[] {new DirectoryEntry()} : listed.toArray(DirectoryEntry[]::new);
        }
        public Property[] getProperties(java.io.File file, boolean descend) { return new Property[] {new Property(file, "after")}; }
        public Property[] getProperties(String url, Object revision, Object peg, boolean recurse) { return new Property[] {new Property(null, "before")}; }
        public Annotations annotate(java.io.File file, Object start, Object end) { return new Annotations(); }
        public Summary[] diffSummarize(String url, Object peg, Object start, Object end, int depth, boolean ignoreAncestry) {
            if (depth != 5) throw new AssertionError("wrong Subclipse depth constant");
            return new Summary[] {new Summary()};
        }
    }
    public static final class ByteAwareJhlClientAdapter extends JhlClientAdapter {
        String charset, end; Revision anchor; boolean fail, urlReplacement;
        public Annotations annotateWithCharset(java.io.File file, Object start, Object end, Object peg,
                boolean ignoreMime, boolean merged, String charset) {
            calls.incrementAndGet();
            if (fail) throw new IllegalArgumentException("invalid encoding");
            this.charset = charset; this.anchor = (Revision) peg;
            this.end = Long.toString(((Revision) end).getNumber());
            return new Annotations("あいう");
        }
        @Override public Annotations annotate(java.io.File file, Object start, Object end) {
            throw new AssertionError("legacy decode was used");
        }
        @Override public Annotations annotate(SVNUrl url, Object from, Object to, Object peg, boolean ignoreMimeType, boolean merged) {
            return new Annotations(urlReplacement ? "\ufffd" : "あいう");
        }
    }
    public static final class Info {
        private final java.io.File file; private final String url;
        private String schedule = "normal", copySource;
        Info(java.io.File file, String schedule, String copySource) { this(file); this.schedule = schedule; this.copySource = copySource; }
        public String getSchedule() { return schedule; }
        public SVNUrl getCopyUrl() { return copySource == null ? null : new SVNUrl(copySource); }
        public Revision getCopyRev() { return copySource == null ? null : new Revision(4); }
        private Revision committed() { return schedule.equals("normal") || schedule.equals("delete") || copySource != null ? new Revision() : null; }
        Info(java.io.File file) { this(file, !file.getName().endsWith(".txt") ? "file:///repo/branches/V2" : "file:///repo/branches/V2/a.txt"); }
        Info(java.io.File file, String url) { this.file = file; this.url = url; }
        public java.io.File getFile() { return file; } public String getUrl() { return url; }
        public String getUrlString() { return getUrl(); } public String getRepository() { return "file:///repo"; }
        public String getUuid() { return "uuid"; } public String getNodeKind() { return file!=null && file.getName().equals("untracked.txt") ? null : file!=null && file.getName().equals("victim.txt") ? "none" : url.endsWith(".txt") ? "file" : "directory"; }
        public Revision getRevision() { return committed(); } public Revision getLastChangedRevision() { return committed(); }
        public String getLastCommitAuthor() { return "user"; } public Date getLastChangedDate() { return Date.from(Instant.EPOCH); }
    }
    public static final class Status {
        private final java.io.File file; private final String text; private final boolean copied;
        Status(java.io.File file, String text, boolean copied) { this.file = file; this.text = text; this.copied = copied; }
        public java.io.File getFile() { return file; } public String getTextStatus() { return text; } public boolean isCopied() { return copied; }
        public String getPropStatus() { return "non-svn"; } public String getRepositoryTextStatus() { return "non-svn"; }
        public String getRepositoryPropStatus() { return "non-svn"; }
        public String getNodeKind() { return file.getName().endsWith(".txt") ? "file" : "directory"; } public Revision getRevision() { return new Revision(); }
        public boolean isWcLocked() { return false; } public boolean isSwitched() { return false; }
        public boolean isFileExternal() { return false; } public boolean hasTreeConflict() { return false; }
    }
    public static final class DirectoryEntry {
        private final String path, kind; DirectoryEntry() { this("a.txt", "file"); }
        DirectoryEntry(String path, String kind) { this.path = path; this.kind = kind; }
        public String getPath() { return path; } public String getNodeKind() { return kind; }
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
        private final String text;
        Annotations() { this("old"); }
        Annotations(String text) { this.text = text; }
        public int numberOfLines() { return 1; } public long getRevision(int line) { return 7; }
        public String getAuthor(int line) { return "user"; } public String getLine(int line) { return text; }
    }
    public static final class Summary {
        private final String kind, path; private final boolean propertiesChanged;
        Summary() { this("modified",true,"a.txt"); }
        Summary(String kind, boolean propertiesChanged, String path) {this.kind=kind;this.propertiesChanged=propertiesChanged;this.path=path;}
        public String getDiffKind() { return kind; } public boolean propsChanged() { return propertiesChanged; } public String getPath() { return path; }
    }
    private static void require(boolean value, String label) { if (!value) throw new AssertionError(label); }
}
