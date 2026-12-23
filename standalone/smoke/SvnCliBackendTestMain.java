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
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
