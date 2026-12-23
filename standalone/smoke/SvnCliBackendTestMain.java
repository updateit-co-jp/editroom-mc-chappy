package jp.updateit.editroom.mcchappy.svn.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import jp.updateit.editroom.mcchappy.core.svn.*;

/** Runs the real product backend; only runtime installation resolution is replaced by a test fixture. */
public final class SvnCliBackendTestMain {
    private SvnCliBackendTestMain() { }
    public static void main(String[] args) throws Exception {
        SvnCliRuntime.selected = Path.of(args[0]).toAbsolutePath();
        Path wc = Path.of(args[1]).toAbsolutePath(), file = wc.resolve("日本語 a@b.txt");
        SvnCliBackend backend = new SvnCliBackend(null);
        var context = new SvnExecutionContext(() -> false, Instant.now().plusSeconds(30),
                (server, realm) -> { throw new SvnToolException("Unexpected authentication"); }, p -> StandardCharsets.UTF_8);
        if (args.length > 2 && args[2].equals("cat-encodings")) {
            for (String name : List.of("le.txt", "be.txt", "utf8.txt", "broken.bin", "true.bin")) {
                Path path = wc.resolve(name);
                var request = new SvnResolvedRequest(SvnRequestParser.parse("cat", Map.of("path",path.toString(),
                        "startLine",2,"maxLines",1)), path, List.of());
                var result = (SvnResult.TextResult) backend.execute(request,context);
                require(name.endsWith(".bin") ? result.binary() : !result.binary() && result.text().equals("日本ABC"),
                        "cat mixed encoding on the real CLI: "+name+" "+result);
            }
            System.out.println("REAL SVN CAT: UTF-16LE/BE, UTF-8, malformed and binary inputs passed");
            return;
        }
        if (args.length > 2) { checkUncommitted(backend, wc, context); return; }
        for (SvnOperation operation : SvnOperation.values()) {
            if (!operation.readOnly()) continue;
            Path target = operation == SvnOperation.LIST ? wc : file;
            Map<String, Object> arguments = operation == SvnOperation.PROPGET
                    ? Map.of("path", target.toString(), "name", "test:property") : Map.of("path", target.toString());
            var request = new SvnResolvedRequest(SvnRequestParser.parse(operation.toolName(), arguments), target, List.of());
            var result = backend.execute(request, context);
            boolean populated = switch (result) {
                case SvnResult.LogResult r -> r.entries().size() == 1 && r.entries().getFirst().message().equals("fixture initial revision");
                case SvnResult.DiffResult r -> r.unifiedDiff().contains("-second line") && r.unifiedDiff().contains("+changed line");
                case SvnResult.InfoResult r -> r.entries().size() == 1 && r.entries().getFirst().revision() == 1;
                case SvnResult.StatusResult r -> r.entries().size() == 1 && r.entries().getFirst().itemStatus().equals("modified");
                case SvnResult.ListResult r -> r.entries().size() == 1 && r.entries().getFirst().path().equals(file.getFileName().toString());
                case SvnResult.BlameResult r -> r.lines().size() == 2 && r.lines().get(1).text().equals("second line");
                case SvnResult.PropListResult r -> r.properties().size() == 1 && r.properties().getFirst().name().equals("test:property");
                case SvnResult.TextResult r -> r.text().contains("second line") && !r.binary();
                default -> false;
            };
            require(populated, operation + " lost SVN data");
        }
        var diffRequest = new SvnResolvedRequest(SvnRequestParser.parse("diff", Map.of("path", file.toString(), "revisionFrom", "1", "revisionTo", "1")), file, List.of());
        var diff = (SvnResult.DiffResult) backend.execute(diffRequest, context);
        require(diff.unifiedDiff().isEmpty(), "native equal-revision diff must be empty before formatting");
        String diffText = SvnResultFormatter.format(diff, diffRequest, "cli");
        require(diffText.contains("Comparison: 1 -> 1") && diffText.contains("No differences found") && diffText.contains("Target: "), "equal revision diff explanation");
        var logRequest = new SvnResolvedRequest(SvnRequestParser.parse("log", Map.of("path", wc.toString(), "revisionStart", "0", "revisionEnd", "0")), wc, List.of());
        var log = (SvnResult.LogResult) backend.execute(logRequest, context);
        require(log.entries().isEmpty(), "revision zero log fixture");
        String logText = SvnResultFormatter.format(log, logRequest, "cli");
        require(logText.contains("Revision range: 0:0") && logText.contains("0 entries"), "empty native log explanation");
        var checkWarnings = SvnCliBackend.class.getDeclaredMethod("rejectWarnings", SvnCliProcess.Output.class);
        checkWarnings.setAccessible(true);
        try {
            checkWarnings.invoke(null, new SvnCliProcess.Output("<log/>".getBytes(StandardCharsets.UTF_8),
                    "svn: warning: W155010: hidden URL and credentials".getBytes(StandardCharsets.UTF_8), 0));
            throw new AssertionError("zero-exit warning accepted as a clean result");
        } catch (java.lang.reflect.InvocationTargetException expected) {
            require(expected.getCause() instanceof SvnToolException && expected.getCause().getMessage().contains("W155010")
                    && !expected.getCause().getMessage().contains("credentials"), "warning reason and redaction");
        }
        System.out.println("REAL SVN PRODUCT BACKEND: NINE READ RESULTS / EMPTY DIFF AND LOG / WARNING REJECTION PASSED");
    }
    /** svn info gives a sentence instead of a revision for items that have never been committed. */
    private static void checkUncommitted(SvnCliBackend backend, Path wc, SvnExecutionContext context) throws Exception {
        Path added = wc.resolve("追加 a@b.txt");
        for (var expected : Map.of(added, "", wc.resolve("replaced.txt"), "", wc.resolve("copied.txt"), "1").entrySet()) {
            Path file = expected.getKey();
            var info = (SvnResult.InfoResult) run(backend, "info", Map.of("path", file.toString()), file, context);
            Long revision = info.entries().getFirst().revision();
            require(expected.getValue().equals(revision == null ? "" : revision.toString()), "revision of " + file + ": " + revision);
        }
        var status = (SvnResult.StatusResult) run(backend, "status", Map.of("path", wc.toString()), wc, context);
        require(status.entries().size() == 3, "status of uncommitted items: " + status);
        var diff = (SvnResult.DiffResult) run(backend, "diff", Map.of("path", added.toString()), added, context);
        require(diff.unifiedDiff().contains("+added"), "diff of an added file: " + diff.unifiedDiff());
        var scope = new jp.updateit.editroom.mcchappy.core.ProjectScope(wc,
                List.of(new jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot("P", wc)), true);
        SvnCommitGuard.validate(scope, List.of(added), backend::execute, context);
        var commit = new SvnResolvedRequest(SvnRequestParser.parse("commit",
                Map.of("paths", List.of(added.toString()), "message", "commit an added file")), null, List.of(added));
        require(backend.execute(commit, context) instanceof SvnResult.CommitResult result && result.revision() == 2, "commit of an added file");
        System.out.println("REAL SVN PRODUCT BACKEND: ADDED / COPIED / REPLACED ITEMS PASSED");
    }
    private static SvnResult run(SvnCliBackend backend, String operation, Map<String, Object> input, Path target, SvnExecutionContext context) throws Exception {
        return backend.execute(new SvnResolvedRequest(SvnRequestParser.parse(operation, input), target, List.of()), context);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
