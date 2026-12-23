package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Real filesystem coverage for tools which produce no structured file-change event. */
public final class WorkspaceChangeCaptureTestMain {
    private static int passed;
    private static int skipped;

    private WorkspaceChangeCaptureTestMain() { }

    @FunctionalInterface private interface Case { void run(Path directory) throws Exception; }

    public static void main(String[] args) throws Exception {
        check("six SVN-style files in external projects, MS932/CRLF and UTF8/LF", WorkspaceChangeCaptureTestMain::sixFiles);
        check("dirty baseline is preserved; unrelated pre-existing edits excluded", WorkspaceChangeCaptureTestMain::dirtyBaseline);
        check("added and deleted files retain exact endpoints", WorkspaceChangeCaptureTestMain::addDelete);
        check("same length and timestamp does not hide a write", WorkspaceChangeCaptureTestMain::sameMetadata);
        check("result keeps historical endpoints after later disk changes", WorkspaceChangeCaptureTestMain::immutableResult);
        check("binary and oversized changes remain in the file list", WorkspaceChangeCaptureTestMain::unavailableText);
        check("strict decoding never records replacement characters", WorkspaceChangeCaptureTestMain::strictDecoding);
        check("BOM and newline bytes are retained", WorkspaceChangeCaptureTestMain::bomAndNewlines);
        check("overlapping roots are deduplicated; build output and derived folders are excluded", WorkspaceChangeCaptureTestMain::overlapAndFolders);
        check("only VCS and Eclipse metadata are excluded", WorkspaceChangeCaptureTestMain::metadata);
        check("symlink targets outside the selection are not read", WorkspaceChangeCaptureTestMain::outsideLink);
        check("a selected root replaced by an outside symlink is incomplete", WorkspaceChangeCaptureTestMain::rootReplacedByLink);
        check("a nested directory replaced by a link does not invent child deletions", WorkspaceChangeCaptureTestMain::nestedDirectoryReplacedByLink);
        check("a selected root's ancestor rebound to an outside link is not traversed", WorkspaceChangeCaptureTestMain::ancestorReplacedByLink);
        check("raw snapshot disk limits do not consume the other endpoint budget", WorkspaceChangeCaptureTestMain::totalSpoolBudget);
        check("hash and raw-storage limits have distinct coverage states", WorkspaceChangeCaptureTestMain::byteLimits);
        check("partial baseline does not invent additions", WorkspaceChangeCaptureTestMain::partialBaseline);
        check("partial final listing does not invent deletions", WorkspaceChangeCaptureTestMain::partialFinal);
        check("time-limit omission is not an unchanged result", WorkspaceChangeCaptureTestMain::timeLimit);
        check("missing roots distinguish actual creation and deletion", WorkspaceChangeCaptureTestMain::missingRoots);
        check("user exclusions prune nested output and reported paths", WorkspaceChangeCaptureTestMain::userExclusions);
        check("unchanged files produce an empty complete result", WorkspaceChangeCaptureTestMain::unchanged);
        check("reported edits reverted by native commands retain equal endpoints", WorkspaceChangeCaptureTestMain::reportedRevert);
        check("reported paths cannot extend scope or invent a reverted unknown file", WorkspaceChangeCaptureTestMain::reportedScopeAndUnknown);
        check("80 MiB unchanged text cannot starve 49 changed source comparisons", WorkspaceChangeCaptureTestMain::largeWorkspace);
        check("streaming many changed files stays below a 64 MiB heap", WorkspaceChangeCaptureTestMain::streamedLargeChanges);
        check("unchanged final bytes reuse the baseline without a second disk copy", WorkspaceChangeCaptureTestMain::unchangedStorageReuse);
        check("abandoned snapshots close idempotently and cannot be reused", WorkspaceChangeCaptureTestMain::abandonedSnapshot);
        check("consumer failure closes all temporary request contents", WorkspaceChangeCaptureTestMain::consumerFailure);
        check("fatal capture failure cannot leak a private original source copy", WorkspaceChangeCaptureTestMain::fatalCaptureFailure);
        check("interrupted final capture closes temporary request contents", WorkspaceChangeCaptureTestMain::interruptedFinish);
        check("private snapshot file corruption cannot invent comparison text", WorkspaceChangeCaptureTestMain::corruptSpool);
        check("temporary final-storage failure keeps known changed rows and cleans up", WorkspaceChangeCaptureTestMain::finalStorageFailure);
        check("boundary charset changes do not decode the old bytes with the new encoding", WorkspaceChangeCaptureTestMain::boundaryCharset);
        check("capture storage inside a selected temporary root is never captured", WorkspaceChangeCaptureTestMain::storageExcluded);
        System.out.println("Workspace change capture: " + passed + " PASS, " + skipped + " SKIP");
    }

    private static void check(String label, Case test) throws Exception {
        Path directory = Files.createTempDirectory("codex-workspace-capture-").toRealPath();
        try {
            int previousSkipped = skipped;
            test.run(directory);
            if (skipped == previousSkipped) {
                passed++;
                System.out.println("PASS: " + label);
            } else System.out.println("SKIP: " + label);
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void sixFiles(Path directory) throws Exception {
        Files.createDirectories(directory.resolve("workspace"));
        Path admin = Files.createDirectories(directory.resolve("external/admin"));
        Path service = Files.createDirectories(directory.resolve("external/service"));
        Charset ms932 = Charset.forName("windows-31j");
        List<Path> files = List.of(
                service.resolve("service/src/main/java/jp/updateit/apis/service/management/command/ActiveDirectoryHostCommand.java"),
                service.resolve("service/src/main/java/jp/updateit/apis/service/management/ManagementFacade.java"),
                admin.resolve("src/jp/updateit/admin/activedirectory/views/AdHostEditDialog.java"),
                admin.resolve("src/jp/updateit/admin/activedirectory/views/Messages.java"),
                admin.resolve("src/jp/updateit/admin/activedirectory/views/messages.properties"),
                admin.resolve("src/jp/updateit/admin/activedirectory/views/messages_ja.properties"));
        for (int i = 0; i < files.size(); i++) {
            Path file = files.get(i);
            Files.createDirectories(file.getParent());
            Files.writeString(file, i < 4 ? "// 変更前の管理者確認\r\nold " + i + "\r\n" : "message=変更前 " + i + "\n",
                    i < 4 ? ms932 : StandardCharsets.UTF_8);
        }
        write(admin.resolve(".svn/wc.db"), "metadata before");
        WorkspaceChangeCapture.Snapshot snapshot = WorkspaceChangeCapture.capture(List.of(admin, service),
                path -> path.toString().endsWith(".java") ? ms932 : StandardCharsets.UTF_8);
        for (int i = 0; i < files.size(); i++) {
            Files.writeString(files.get(i), i < 4 ? "// 変更後の管理者確認\r\nnew " + i + "\r\n" : "message=変更後 " + i + "\n",
                    i < 4 ? ms932 : StandardCharsets.UTF_8);
        }
        write(admin.resolve(".svn/wc.db"), "metadata after");
        WorkspaceChangeCapture.Result result = snapshot.finish();
        complete(result);
        equal(6, result.changes().size(), "all six native writes must be collected");
        for (int i = 0; i < files.size(); i++) {
            var change = change(result, files.get(i));
            equal("update", change.kind(), "modified status");
            require(change.available(), "MS932 must be decoded with the supplied Eclipse charset");
            equal(i < 4 ? "// 変更前の管理者確認\r\nold " + i + "\r\n" : "message=変更前 " + i + "\n",
                    change.before(), "exact request-start contents");
            equal(i < 4 ? "// 変更後の管理者確認\r\nnew " + i + "\r\n" : "message=変更後 " + i + "\n",
                    change.after(), "exact request-completion contents");
        }
    }

    private static void dirtyBaseline(Path directory) throws Exception {
        Path untouched = write(directory.resolve("already-dirty.txt"), "unsaved-to-SCM user edit\n");
        Path edited = write(directory.resolve("edited.txt"), "user's dirty baseline\n");
        var snapshot = capture(directory);
        write(edited, "user's dirty baseline\nCodex addition\n");
        var result = snapshot.finish();
        complete(result);
        equal(1, result.changes().size(), "pre-existing dirty file is not a new change");
        require(result.changes().stream().noneMatch(value -> value.path().equals(untouched)), "untouched dirty file excluded");
        equal("user's dirty baseline\n", change(result, edited).before(), "before is not the SCM base");
    }

    private static void addDelete(Path directory) throws Exception {
        Path removed = write(directory.resolve("remove.txt"), "original\r\n");
        var snapshot = capture(directory);
        Files.delete(removed);
        Path added = write(directory.resolve("new/deep/add.txt"), "new\n");
        var result = snapshot.finish();
        complete(result);
        equal(2, result.changes().size(), "addition and deletion");
        equal("delete", change(result, removed).kind(), "deleted marker");
        equal("original\r\n", change(result, removed).before(), "deleted original");
        equal("", change(result, removed).after(), "deleted empty endpoint");
        equal("add", change(result, added).kind(), "added marker");
        equal("", change(result, added).before(), "added empty endpoint");
        equal("new\n", change(result, added).after(), "added bytes");
    }

    private static void sameMetadata(Path directory) throws Exception {
        Path file = write(directory.resolve("same-size.txt"), "before\n");
        FileTime timestamp = Files.getLastModifiedTime(file);
        var snapshot = capture(directory);
        write(file, "after!\n");
        Files.setLastModifiedTime(file, timestamp);
        var result = snapshot.finish();
        complete(result);
        equal(1, result.changes().size(), "a SHA256 difference overrides identical size/mtime");
        equal("before\n", change(result, file).before(), "original content");
        equal("after!\n", change(result, file).after(), "new content");
    }

    private static void immutableResult(Path directory) throws Exception {
        Path file = write(directory.resolve("history.txt"), "initial\n");
        var snapshot = capture(directory);
        write(file, "completion\n");
        var result = snapshot.finish();
        write(file, "later external write\n");
        equal("initial\n", change(result, file).before(), "saved before remains immutable");
        equal("completion\n", change(result, file).after(), "saved after does not consult disk");
        try {
            result.changes().clear();
            throw new AssertionError("result list must be immutable");
        } catch (UnsupportedOperationException expected) { }
    }

    private static void unavailableText(Path directory) throws Exception {
        Path binary = directory.resolve("binary.dat");
        Files.write(binary, new byte[] { 0, 1, 2 });
        Path large = directory.resolve("large.txt");
        byte[] bytes = new byte[2 * 1024 * 1024 + 1];
        java.util.Arrays.fill(bytes, (byte) 'a');
        Files.write(large, bytes);
        var snapshot = capture(directory);
        Files.write(binary, new byte[] { 0, 1, 3 });
        bytes[bytes.length - 1] = 'b';
        Files.write(large, bytes);
        var result = snapshot.finish();
        complete(result);
        equal(2, result.changes().size(), "binary/large changes must remain visible");
        require(!change(result, binary).available() && change(result, binary).note().contains("Binary"), "binary reason");
        require(!change(result, large).available() && change(result, large).note().contains("per-file"), "large reason");
    }

    private static void strictDecoding(Path directory) throws Exception {
        Path file = directory.resolve("invalid-utf8.txt");
        Files.write(file, new byte[] { (byte) 0xc3, 0x28 });
        var snapshot = capture(directory);
        Files.write(file, new byte[] { (byte) 0xc3, 0x29 });
        var result = snapshot.finish();
        complete(result);
        var change = change(result, file);
        require(change.available(), "a wrong encoding setting must still show the comparison");
        require(change.before().contains("\ufffd") && change.after().contains("\ufffd"),
                "undecodable bytes must be shown as replacement characters, not hidden");
    }

    private static void bomAndNewlines(Path directory) throws Exception {
        Path file = write(directory.resolve("bom.txt"), "\ufeffone\r\ntwo\r\n");
        var snapshot = capture(directory);
        write(file, "one\ntwo\n");
        var result = snapshot.finish();
        complete(result);
        equal("\ufeffone\r\ntwo\r\n", change(result, file).before(), "BOM and CRLF retained");
        equal("one\ntwo\n", change(result, file).after(), "LF endpoint retained");
    }

    private static void overlapAndFolders(Path directory) throws Exception {
        List<Path> outputs = new ArrayList<>();
        for (String name : List.of("target", "build", "bin", "dist", "out", "node_modules", ".gradle", "generated")) {
            outputs.add(write(directory.resolve(name).resolve("value.txt"), "before\n"));
        }
        List<Path> sources = new ArrayList<>();
        for (String name : List.of(".settings", "src", "src/build", "src/bin")) {
            sources.add(write(directory.resolve(name).resolve("value.txt"), "before\n"));
        }
        // "generated" stands in for an Eclipse derived folder at any depth.
        var snapshot = WorkspaceChangeCapture.capture(List.of(directory, directory.resolve("src"), directory),
                null, WorkspaceChangeCapture.defaultLimits(), Set.of(directory.resolve("generated")));
        for (Path file : outputs) write(file, "after\n");
        for (Path file : sources) write(file, "after\n");
        write(directory.resolve("bin").resolve("Added.class"), "new\n");
        var result = snapshot.finish(Set.of(directory.resolve("bin").resolve("value.txt")));
        complete(result);
        equal(sources.size(), result.changes().size(), "build output excluded; nested source folders and roots deduplicated");
        for (Path file : sources) require(change(result, file) != null, "source change listed: " + file);
    }

    private static void metadata(Path directory) throws Exception {
        List<Path> files = new ArrayList<>();
        for (String name : List.of(".git", ".svn", ".hg", ".metadata")) {
            files.add(write(directory.resolve(name).resolve("database"), "before"));
        }
        Path source = write(directory.resolve("source.java"), "before");
        var snapshot = capture(directory);
        for (Path file : files) write(file, "after");
        write(source, "after");
        var result = snapshot.finish();
        complete(result);
        equal(1, result.changes().size(), "VCS/Eclipse metadata excluded");
        equal(source, result.changes().getFirst().path(), "only source file");
    }

    private static void outsideLink(Path directory) throws Exception {
        Path project = Files.createDirectories(directory.resolve("project"));
        Path outside = write(directory.resolve("outside/secret.txt"), "outside before");
        Path link = project.resolve("outside-link");
        if (!symlink(link, outside)) return;
        var snapshot = WorkspaceChangeCapture.capture(List.of(project), path -> {
            require(path.startsWith(project), "charset resolver must never see the outside target");
            return StandardCharsets.UTF_8;
        });
        write(outside, "outside after");
        var unchanged = snapshot.finish();
        complete(unchanged);
        equal(0, unchanged.changes().size(), "outside target change is not a selected project change");
        var nextSnapshot = WorkspaceChangeCapture.capture(List.of(project), null);
        Files.delete(link);
        Files.createSymbolicLink(link, directory.resolve("different-outside.txt"));
        var changed = nextSnapshot.finish();
        complete(changed);
        equal(1, changed.changes().size(), "the link itself can change");
        require(!change(changed, link).available(), "link target is not shown as file contents");
    }

    private static void rootReplacedByLink(Path directory) throws Exception {
        Path project = Files.createDirectories(directory.resolve("project"));
        Path file = write(project.resolve("source.txt"), "original");
        Path outside = Files.createDirectories(directory.resolve("outside"));
        write(outside.resolve("secret.txt"), "must not be read");
        Path probe = directory.resolve("link-probe");
        if (!symlink(probe, outside)) return;
        Files.delete(probe);
        var snapshot = capture(project);
        Files.move(project, directory.resolve("moved-project"));
        Files.createSymbolicLink(project, outside);
        var result = snapshot.finish();
        require(!result.complete() && result.diagnostic() != null, "replacement root is unknown, not empty");
        require(result.changes().stream().noneMatch(value -> value.path().equals(file)), "unknown root does not invent a deletion");
        require(result.changes().stream().noneMatch(value -> value.path().startsWith(outside)), "outside root never scanned");
    }

    private static void byteLimits(Path directory) throws Exception {
        Path file = write(directory.resolve("source.txt"), "old\n");
        var textLimited = WorkspaceChangeCapture.capture(List.of(directory), null,
                new WorkspaceChangeCapture.Limits(100, 1_000_000, 30_000, 0, 1_000));
        var hashLimited = WorkspaceChangeCapture.capture(List.of(directory), null,
                new WorkspaceChangeCapture.Limits(100, 0, 30_000, 1_000, 1_000));
        write(file, "new longer\n");
        var text = textLimited.finish();
        complete(text);
        require(!change(text, file).available(), "raw-storage budget does not hide known changed file");
        var hashed = hashLimited.finish();
        require(!hashed.complete() && hashed.diagnostic().contains("hashing"), "unhashed data means incomplete coverage");
        equal("update", change(hashed, file).kind(), "different known length still proves an update");
        require(!change(hashed, file).available(), "unreadable bytes cannot create a text comparison");
    }

    private static void nestedDirectoryReplacedByLink(Path directory) throws Exception {
        Path project = Files.createDirectories(directory.resolve("project"));
        Path folder = Files.createDirectories(project.resolve("folder"));
        Path file = write(folder.resolve("source.txt"), "old\n");
        Path outside = Files.createDirectories(directory.resolve("outside"));
        Path probe = directory.resolve("link-probe");
        if (!symlink(probe, outside)) return;
        Files.delete(probe);
        var snapshot = capture(project);
        Files.move(folder, outside.resolve("moved-folder"));
        Files.createSymbolicLink(folder, outside.resolve("moved-folder"));
        var result = snapshot.finish();
        require(!result.complete(), "children hidden behind a new link are unknown");
        require(result.changes().stream().noneMatch(value -> value.path().equals(file)), "no invented child deletion");
        equal("update", change(result, folder).kind(), "directory-to-link replacement is not a new path");
        require(!change(result, folder).available(), "directory/link replacement has no text comparison");
    }

    private static void totalSpoolBudget(Path directory) throws Exception {
        Path one = write(directory.resolve("one.txt"), "1111");
        Path two = write(directory.resolve("two.txt"), "2222");
        var snapshot = WorkspaceChangeCapture.capture(List.of(directory), null,
                new WorkspaceChangeCapture.Limits(100, 1_000_000, 30_000, 16, 1_000));
        write(one, "aaaa");
        write(two, "bbbb");
        var result = snapshot.finish();
        complete(result);
        equal(2, result.changes().size(), "text retention does not limit change detection");
        equal(2L, result.changes().stream().filter(WorkspaceChangeCapture.Change::available).count(),
                "the 16-byte raw disk bound fits both 8-byte endpoints independently");
        equal("1111", change(result, one).before(), "first complete before endpoint");
        equal("aaaa", change(result, one).after(), "first complete after endpoint");
        equal("2222", change(result, two).before(), "second complete before endpoint");
        equal("bbbb", change(result, two).after(), "second complete after endpoint");
    }

    private static void ancestorReplacedByLink(Path directory) throws Exception {
        Path ancestor = Files.createDirectories(directory.resolve("parent"));
        Path project = Files.createDirectories(ancestor.resolve("project"));
        Path file = write(project.resolve("source.txt"), "original\n");
        Path outside = Files.createDirectories(directory.resolve("outside"));
        write(outside.resolve("project/secret.txt"), "outside contents\n");
        Path probe = directory.resolve("link-probe");
        if (!symlink(probe, outside)) return;
        Files.delete(probe);
        var snapshot = capture(project);
        Files.move(ancestor, directory.resolve("moved-parent"));
        Files.createSymbolicLink(ancestor, outside);
        var result = snapshot.finish();
        require(!result.complete(), "root ancestry changed after it was selected");
        require(result.changes().stream().noneMatch(value -> value.path().equals(file)), "unknown ancestor does not invent deletion");
        require(result.changes().stream().noneMatch(value -> value.path().getFileName().toString().equals("secret.txt")),
                "outside filenames must not enter the captured result");
    }

    private static void partialBaseline(Path directory) throws Exception {
        Path first = write(directory.resolve("one.txt"), "one");
        Path second = write(directory.resolve("two.txt"), "two");
        var snapshot = WorkspaceChangeCapture.capture(List.of(directory), null,
                new WorkspaceChangeCapture.Limits(1, 1_000_000, 30_000, 1_000, 1_000));
        Files.delete(first);
        Files.delete(second);
        Path newFile = write(directory.resolve("new.txt"), "new");
        var result = snapshot.finish();
        require(!result.complete(), "baseline listing omitted files");
        require(result.changes().stream().noneMatch(value -> value.path().equals(newFile)),
                "absence from an incomplete baseline cannot prove an addition");
    }

    private static void partialFinal(Path directory) throws Exception {
        Path original = write(directory.resolve("original.txt"), "old");
        var snapshot = WorkspaceChangeCapture.capture(List.of(directory), null,
                new WorkspaceChangeCapture.Limits(1, 1_000_000, 30_000, 1_000, 1_000));
        Files.delete(original);
        write(directory.resolve("new-one.txt"), "one");
        write(directory.resolve("new-two.txt"), "two");
        var result = snapshot.finish();
        require(!result.complete(), "final listing omitted files");
        require(result.changes().stream().noneMatch(value -> value.path().equals(original)),
                "absence from an incomplete final listing cannot prove a deletion");
    }

    private static void timeLimit(Path directory) throws Exception {
        Path file = write(directory.resolve("source.txt"), "before");
        var snapshot = WorkspaceChangeCapture.capture(List.of(directory), null,
                new WorkspaceChangeCapture.Limits(100, 1_000, 0, 1_000, 1_000));
        write(file, "after");
        var result = snapshot.finish();
        require(!result.complete() && result.diagnostic().contains("time limit"), "time omission must be reported");
        equal(0, result.changes().size(), "unknown snapshots do not invent file status");
    }

    private static void missingRoots(Path directory) throws Exception {
        Path root = directory.resolve("not-yet-created");
        var beforeCreation = capture(root);
        Path file = write(root.resolve("new.txt"), "new\n");
        var created = beforeCreation.finish();
        complete(created);
        equal("add", change(created, file).kind(), "new root contains actual additions");
        var beforeDeletion = capture(root);
        Files.delete(file);
        Files.delete(root);
        var deleted = beforeDeletion.finish();
        complete(deleted);
        equal("delete", change(deleted, file).kind(), "missing final root is an actual deletion");
    }

    private static void userExclusions(Path directory) throws Exception {
        Path ignored = write(directory.resolve("nested/bin/A.class"), "before");
        Path source = write(directory.resolve("src/build/Main.java"), "before");
        Path build = write(directory.resolve("build/visible.txt"), "before");
        var snapshot = WorkspaceChangeCapture.capture(List.of(directory), path -> StandardCharsets.UTF_8,
                WorkspaceChangeCapture.defaultLimits(), Set.of(), path -> path.toString().replace('\\', '/').contains("/bin/"));
        write(ignored, "after"); write(source, "after"); write(build, "after");
        Path added = write(directory.resolve("new/bin/New.class"), "after");
        var result = snapshot.finish(Set.of(ignored, added, build));
        complete(result);
        equal(2, result.changes().size(), "only unexcluded source and explicitly included build remain");
        require(result.changes().stream().noneMatch(change -> change.path().equals(ignored) || change.path().equals(added)), "excluded reported paths stay excluded");
    }

    private static void unchanged(Path directory) throws Exception {
        write(directory.resolve("source.txt"), "unchanged\r\n");
        var result = capture(directory).finish();
        complete(result);
        equal(0, result.changes().size(), "unchanged bytes");
    }

    private static void reportedRevert(Path directory) throws Exception {
        Path file = write(directory.resolve("reverted.txt"), "\ufefforiginal\r\n");
        Path transientFile = directory.resolve("transient.txt");
        var snapshot = capture(directory);
        write(file, "intermediate patch\n");
        write(transientFile, "temporarily added\n");
        write(file, "\ufefforiginal\r\n");
        Files.delete(transientFile);
        var result = snapshot.finish(Set.of(file, transientFile));
        complete(result);
        equal(2, result.changes().size(), "both reverted reports need authoritative endpoints");
        var reverted = change(result, file);
        equal("update", reverted.kind(), "reverted existing file remains a touched update");
        require(reverted.available() && reverted.note().contains("reverted"), "explicit proven revert");
        equal("\ufefforiginal\r\n", reverted.before(), "original bytes decoded exactly");
        equal(reverted.before(), reverted.after(), "a transient patch must not become the saved final result");
        var transientChange = change(result, transientFile);
        equal("update", transientChange.kind(), "add then delete has no net file status");
        equal("", transientChange.before(), "absent before");
        equal("", transientChange.after(), "absent after");
        require(transientChange.available() && transientChange.note().contains("No net file change"), "verified absent endpoints");
    }

    private static void reportedScopeAndUnknown(Path directory) throws Exception {
        Path project = Files.createDirectories(directory.resolve("project"));
        Path file = write(project.resolve("source.txt"), "same");
        Path outside = write(directory.resolve("outside.txt"), "outside");
        Path metadata = write(project.resolve(".svn/wc.db"), "not captured");
        var snapshot = capture(project);
        var outsideResult = snapshot.finish(Set.of(outside, Path.of("relative.txt"), project.resolve("../outside.txt"), metadata));
        complete(outsideResult);
        equal(0, outsideResult.changes().size(), "out-of-scope, excluded and relative reports are ignored");
        var unknown = WorkspaceChangeCapture.capture(List.of(project), null,
                new WorkspaceChangeCapture.Limits(100, 0, 30_000, 1_000, 1_000));
        var incomplete = unknown.finish(Set.of(file));
        require(!incomplete.complete(), "unhashed baseline must remain incomplete");
        equal(0, incomplete.changes().size(), "same size without byte evidence does not prove a revert");
        var unlisted = WorkspaceChangeCapture.capture(List.of(project), null,
                new WorkspaceChangeCapture.Limits(100, 1_000, 0, 1_000, 1_000));
        var absentUnknown = unlisted.finish(Set.of(project.resolve("unobserved.txt")));
        require(!absentUnknown.complete(), "uninspected boundaries remain unknown");
        equal(0, absentUnknown.changes().size(), "unknown absence does not prove an add/delete revert");
    }

    // BEGIN BASELINE_COMPATIBLE_LARGE_WORKSPACE
    private static void largeWorkspace(Path directory) throws Exception {
        Path unchanged = Files.createDirectories(directory.resolve("0-unchanged-project"));
        Path edited = Files.createDirectories(directory.resolve("1-edited-project"));
        byte[] bulk = new byte[1024 * 1024];
        java.util.Arrays.fill(bulk, (byte) 'u');
        for (int index = 0; index < 80; index++) Files.write(unchanged.resolve("bulk-" + index + ".txt"), bulk);
        List<Path> files = new ArrayList<>();
        for (int index = 0; index < 49; index++) {
            Path file = edited.resolve("Source" + index + ".java");
            Files.writeString(file, "// 変更前 " + index + "\r\nclass Source" + index + " { int value = 1; }\r\n",
                    StandardCharsets.UTF_8);
            files.add(file);
        }
        var snapshot = WorkspaceChangeCapture.capture(List.of(unchanged, edited), ignored -> StandardCharsets.UTF_8);
        for (int index = 0; index < files.size(); index++) {
            Files.writeString(files.get(index), "// 変更後 " + index + "\r\nclass Source" + index + " { int value = 2; }\r\n",
                    StandardCharsets.UTF_8);
        }
        var result = snapshot.finish();
        if (!result.complete()) throw new AssertionError("Default-limit capture incomplete: " + result.diagnostic());
        int exact = 0;
        for (int index = 0; index < files.size(); index++) {
            Path file = files.get(index);
            var found = result.changes().stream().filter(change -> change.path().equals(file)).findFirst().orElse(null);
            if (found != null && found.available() && "update".equals(found.kind())
                    && found.before().equals("// 変更前 " + index + "\r\nclass Source" + index + " { int value = 1; }\r\n")
                    && found.after().equals("// 変更後 " + index + "\r\nclass Source" + index + " { int value = 2; }\r\n")) exact++;
        }
        System.out.println("  default limits; unchanged_bytes=" + (80L * 1024 * 1024)
                + ", changed_rows=" + result.changes().size() + ", exact_comparisons=" + exact + "/49");
        if (result.changes().size() != 49 || exact != 49) {
            String reason = result.changes().stream().filter(change -> !change.available())
                    .map(WorkspaceChangeCapture.Change::note).findFirst().orElse("missing row or incorrect endpoint");
            throw new AssertionError("All 49 small source files must have exact comparisons despite 80 MiB unchanged text; "
                    + "observed " + exact + "/49. First failure: " + reason);
        }
    }
    // END BASELINE_COMPATIBLE_LARGE_WORKSPACE

    private static void streamedLargeChanges(Path directory) throws Exception {
        String before = "b".repeat(1024 * 1024 - 1) + "\n";
        String after = "a".repeat(1024 * 1024 - 1) + "\n";
        List<Path> files = new ArrayList<>();
        for (int index = 0; index < 40; index++) files.add(write(directory.resolve("large" + index + ".txt"), before));
        var snapshot = capture(directory);
        Path storage = snapshot.storageDirectory();
        for (Path file : files) write(file, after);
        int[] count = {0};
        var completion = snapshot.finish(Set.of(), change -> {
            require(change.available(), "every streamed source comparison must be available: " + change.note());
            equal(before, change.before(), "streamed original");
            equal(after, change.after(), "streamed final");
            count[0]++;
        });
        require(completion.complete() && completion.diagnostic() == null, "streaming coverage complete");
        equal(40, count[0], "all 40 one-MiB source pairs reach the synchronous consumer");
        require(!Files.exists(storage), "streaming finish must delete its raw snapshot files");
    }

    private static void unchangedStorageReuse(Path directory) throws Exception {
        Path edited = write(directory.resolve("edited.txt"), "before\n");
        write(directory.resolve("unchanged.txt"), "u".repeat(2 * 1024 * 1024));
        var snapshot = capture(directory);
        Path storage = snapshot.storageDirectory();
        write(edited, "after\n");
        var completion = snapshot.finish(Set.of(), change -> {
            try {
                equal(6L, Files.size(storage.resolve("after.bytes")), "only changed bytes retained in final storage");
                equal(2L * 1024 * 1024 + 7, Files.size(storage.resolve("before.bytes")), "full immutable baseline raw bytes");
            } catch (IOException failure) { throw new AssertionError(failure); }
            require(change.available(), "edited source comparison available");
            equal("before\n", change.before(), "baseline before");
            equal("after\n", change.after(), "final after");
        });
        require(completion.complete(), "unchanged storage reuse remains complete");
        require(!Files.exists(storage), "temporary source copies removed");
    }

    private static void abandonedSnapshot(Path directory) throws Exception {
        write(directory.resolve("source.txt"), "source retained before an unstarted request\n");
        var snapshot = capture(directory);
        Path storage = snapshot.storageDirectory();
        require(storage != null && Files.isRegularFile(storage.resolve("before.bytes")), "private baseline storage exists");
        if (Files.getFileAttributeView(storage, java.nio.file.attribute.PosixFileAttributeView.class) != null) {
            equal(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(storage),
                    "snapshot directory is owner-only");
            equal(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(storage.resolve("before.bytes")), "raw source copy is owner-only");
        }
        snapshot.close();
        snapshot.close();
        require(!Files.exists(storage), "closing an abandoned request removes all source copies");
        try {
            snapshot.finish();
            throw new AssertionError("closed snapshot must not silently recapture another time interval");
        } catch (IllegalStateException expected) { }
    }

    private static void consumerFailure(Path directory) throws Exception {
        Path file = write(directory.resolve("source.txt"), "before\n");
        var snapshot = capture(directory);
        Path storage = snapshot.storageDirectory();
        write(file, "after\n");
        try {
            snapshot.finish(Set.of(), change -> { throw new IllegalArgumentException("synthetic persistence failure"); });
            throw new AssertionError("consumer failure must propagate");
        } catch (IllegalArgumentException expected) {
            equal("synthetic persistence failure", expected.getMessage(), "original consumer error preserved");
        }
        require(!Files.exists(storage), "consumer failure must remove both endpoint source copies");
        snapshot.close();
    }

    private static void fatalCaptureFailure(Path directory) throws Exception {
        write(directory.resolve("source.txt"), "source before a fatal capture failure\n");
        Path temporary = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        try {
            WorkspaceChangeCapture.capture(List.of(directory), ignored -> {
                throw new AssertionError("synthetic fatal resolver failure");
            });
            throw new AssertionError("fatal resolver error must propagate to the request lifecycle");
        } catch (AssertionError expected) {
            equal("synthetic fatal resolver failure", expected.getMessage(), "original fatal error preserved");
        }
        try (var paths = Files.list(temporary)) {
            require(paths.noneMatch(path -> path.getFileName().toString().startsWith("codex-request-snapshot-")),
                    "a failed baseline transfer must release its private source storage");
        }
    }

    private static void interruptedFinish(Path directory) throws Exception {
        Path file = write(directory.resolve("source.txt"), "before\n");
        var snapshot = capture(directory);
        Path storage = snapshot.storageDirectory();
        write(file, "after\n");
        WorkspaceChangeCapture.Result result;
        Thread.currentThread().interrupt();
        try { result = snapshot.finish(); }
        finally { Thread.interrupted(); }
        require(!result.complete() && result.diagnostic().contains("interrupted"), "interruption is visible");
        require(!Files.exists(storage), "interruption must remove the saved baseline");
    }

    private static void corruptSpool(Path directory) throws Exception {
        Path file = write(directory.resolve("source.txt"), "before\n");
        var snapshot = capture(directory);
        Path storage = snapshot.storageDirectory();
        Files.writeString(storage.resolve("before.bytes"), "wrong!\n");
        write(file, "after\n");
        var result = snapshot.finish();
        complete(result);
        var changed = change(result, file);
        require(!changed.available() && changed.note().contains("integrity check"), "private-store corruption is not authoritative text");
        require(!changed.before().contains("wrong!"), "corrupt bytes never enter a comparison");
        require(!Files.exists(storage), "corrupt raw snapshot is removed");
    }

    private static void finalStorageFailure(Path directory) throws Exception {
        Path file = write(directory.resolve("source.txt"), "before\n");
        var snapshot = capture(directory);
        Path storage = snapshot.storageDirectory();
        Files.createDirectory(storage.resolve("after.bytes"));
        write(file, "after\n");
        var result = snapshot.finish();
        require(!result.complete() && result.diagnostic().contains("storage"), "storage-open failure is explicit");
        var changed = change(result, file);
        require(!changed.available() && changed.note().contains("storage"), "known changed row survives final-storage failure");
        require(!Files.exists(storage), "failed final storage still cleans the original source copy");
    }

    private static void boundaryCharset(Path directory) throws Exception {
        Charset ms932 = Charset.forName("windows-31j");
        Path file = directory.resolve("source.java");
        Files.writeString(file, "// 元の日本語\r\n", ms932);
        var selected = new java.util.concurrent.atomic.AtomicReference<>(ms932);
        var snapshot = WorkspaceChangeCapture.capture(List.of(directory), ignored -> selected.get());
        selected.set(StandardCharsets.UTF_8);
        Files.writeString(file, "// 新しい日本語\n", StandardCharsets.UTF_8);
        var result = snapshot.finish();
        complete(result);
        var changed = change(result, file);
        require(changed.available(), "both valid boundary encodings are available");
        equal("// 元の日本語\r\n", changed.before(), "baseline uses its captured encoding");
        equal("// 新しい日本語\n", changed.after(), "final uses its captured encoding");
    }

    private static void storageExcluded(Path directory) throws Exception {
        // The runner gives this process an otherwise empty private java.io.tmpdir.
        Path selected = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        require(directory.getParent().equals(selected), "test temporary root must be isolated by the runner");
        Path file = write(directory.resolve("source.txt"), "before\n");
        var snapshot = WorkspaceChangeCapture.capture(List.of(selected), null,
                new WorkspaceChangeCapture.Limits(100, 1024 * 1024, 5_000, 1024 * 1024, 1024,
                        WorkspaceChangeCapture.StorageMode.DISK, Set.of()));
        Path storage = snapshot.storageDirectory();
        require(storage.startsWith(selected), "fixture must contain its own snapshot location");
        write(file, "after\n");
        var result = snapshot.finish(Set.of(storage.resolve("before.bytes")));
        complete(result);
        equal(1, result.changes().size(), "internal snapshot writes and reports cannot become project changes");
        equal(file, result.changes().getFirst().path(), "only the actual project source changed");
        require(!Files.exists(storage), "nested temporary storage removed");
    }

    private static WorkspaceChangeCapture.Snapshot capture(Path root) {
        // These cases inspect the private disk spool (storageDirectory), so pin disk mode.
        return WorkspaceChangeCapture.capture(List.of(root), ignored -> StandardCharsets.UTF_8,
                WorkspaceChangeCapture.limits(WorkspaceChangeCapture.DEFAULT_SPOOL_MIB,
                        WorkspaceChangeCapture.StorageMode.DISK, WorkspaceChangeCapture.DEFAULT_TEXT_EXTENSIONS));
    }

    private static WorkspaceChangeCapture.Change change(WorkspaceChangeCapture.Result result, Path path) {
        return result.changes().stream().filter(value -> value.path().equals(path)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing changed path: " + path + "; result=" + result));
    }

    private static Path write(Path file, String contents) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, contents, StandardCharsets.UTF_8);
        return file;
    }

    private static boolean symlink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable) {
            skipped++;
            System.out.println("SKIP: native symlinks unavailable: " + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    private static void complete(WorkspaceChangeCapture.Result result) {
        require(result.complete(), "capture unexpectedly incomplete: " + result.diagnostic());
        require(result.diagnostic() == null, "complete capture must have no failure diagnostic");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void equal(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
    }
}
