package jp.updateit.editroom.mcchappy.svn.cli;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import jp.updateit.editroom.mcchappy.core.svn.*;

/** Every annotated line must keep the author and revision that SVN assigned to that very line. */
public final class SvnBlameAlignmentTestMain {
    private static final AtomicInteger PROMPTS = new AtomicInteger();
    private static final List<String> FAILURES = new ArrayList<>();
    private SvnBlameAlignmentTestMain() { }

    /** Arguments: svn, svn that commits after blame, svn that updates after blame, working copy, race URL, svnserve URL, its working copy. */
    public static void main(String[] args) throws Exception {
        Path svn = Path.of(args[0]), committing = Path.of(args[1]), updating = Path.of(args[2]), wc = Path.of(args[3]), secured = Path.of(args[6]);
        // Changed line "b" belongs to r2; everything else to r1.
        for (String name : List.of("ls", "ps", "nel", "vt", "ff", "cr", "crlf", "plain", "unterminated")) check(name, () -> {
            var lines = blame(svn, wc.resolve(name + ".txt"), Map.of());
            require(lines.size() == 3, "line count " + lines);
            for (int i = 0; i < 3; i++) {
                var line = lines.get(i);
                require(line.lineNumber() == i + 1 && line.revision() == (i == 1 ? 2 : 1), "revision of " + line);
                require(i == 0 ? line.text().startsWith("a") : line.text().equals(i == 1 ? "b2" : "c"), "text of " + line);
                var cat = (SvnResult.TextResult) run(svn, "cat", wc.resolve(name + ".txt"), Map.of("startLine", i + 1, "maxLines", 1));
                require(cat.text().equals(line.text()), "cat line " + (i + 1) + " differs from blame: " + cat);
            }
        });
        check("empty file", () -> require(blame(svn, wc.resolve("empty.txt"), Map.of()).isEmpty(), "empty file has no lines"));
        check("UTF-16LE", () -> require(blame(svn, wc.resolve("utf16.txt"), Map.of()).get(1).text().equals("y"), "UTF-16 text"));
        check("line range", () -> {
            var lines = blame(svn, wc.resolve("ls.txt"), Map.of("startLine", 2, "maxLines", 1));
            require(lines.size() == 1 && lines.getFirst().text().equals("b2") && lines.getFirst().revision() == 2, "selected line " + lines);
        });
        // Each commit prepends a line that names its own revision.
        for (var end : List.of("default", "HEAD", "{2999-01-01}")) check("commit between blame and cat, URL " + end, () -> {
            Map<String, Object> input = new HashMap<>(Map.of("url", args[4]));
            if (!end.equals("default")) input.put("revisionEnd", end);
            matching(blame(committing, wc, input));
        });
        check("commit between blame and cat, explicit HEAD peg", () -> matching(blame(committing, wc, Map.of("url", args[4], "pegRevision", "HEAD"))));
        check("commit between blame and cat, local HEAD", () -> matching(blame(committing, wc.resolve("race.txt"), Map.of("revisionEnd", "HEAD"))));
        // Only the newest line is inside the range HEAD:HEAD; SVN leaves older lines without a revision.
        for (String wrapper : List.of(args[1], args[1] + "-first")) check("HEAD:HEAD with " + Path.of(wrapper).getFileName(), () -> {
            var first = blame(Path.of(wrapper), wc, Map.of("url", args[4], "revisionStart", "HEAD")).getFirst();
            require(first.revision() != null && first.text().equals("r" + first.revision()), "newest line: " + first);
        });
        check("update without a change to the annotated file", () -> matching(blame(updating, wc.resolve("race.txt"), Map.of("revisionEnd", "2"))));
        for (String name : List.of("utf16.txt", "utf16be.txt")) check("misaligned " + name, () -> {
            try { throw new AssertionError("accepted " + blame(svn, wc.resolve("crlf").resolve(name), Map.of())); }
            catch (SvnToolException expected) { require(expected.getMessage().contains("UTF-16"), "diagnostic " + expected); }
        });
        check("file that is not in the configured charset", () -> {
            var lines = blame(svn, wc.resolve("eucjp.txt"), Map.of());
            require(lines.size() == 3 && lines.get(1).text().equals("b2") && lines.get(1).revision() == 2 && lines.get(2).text().equals("c"), "lines " + lines);
            var cat = (SvnResult.TextResult) run(svn, "cat", wc.resolve("eucjp.txt"), Map.of("startLine", 2, "maxLines", 1));
            require(cat.text().equals("b2"), "cat " + cat);
        });
        // This charset can only decode.
        check("detected charset", () -> require(SvnCatText.annotatedLines("日本語の名前\nb\n".getBytes("EUC-JP"), Charset.forName("x-JISAutoDetect"))
                .equals(List.of("日本語の名前", "b")), "auto-detected lines"));
        check("UTF-16 configured for other content", () -> require(SvnCatText.annotatedLines("a\nb\nc".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_16LE)
                .equals(List.of("a", "b", "c")), "UTF-8 content"));
        check("date as the end", () -> {
            var lines = blame(svn, wc, Map.of("url", args[4].replace("race.txt", "plain.txt"), "revisionEnd", "{2020-06-01}"));
            require(lines.get(1).revision() == 1 && lines.get(1).text().equals("b1"), "lines " + lines);
        });
        for (var range : List.of(List.of("HEAD", "{2999-01-01}"), List.of("{2999-01-01}", "HEAD"))) check("commit before blame, " + range, () -> {
            var first = blame(Path.of(args[1] + "-first"), wc, Map.of("url", args[4], "revisionStart", range.get(0), "revisionEnd", range.get(1))).getFirst();
            require(first.revision() != null && first.text().equals("r" + first.revision()), "newest line: " + first);
        });
        check("reverse range from HEAD to a past date", () -> {
            var lines = blame(svn, wc, Map.of("url", args[4].replace("race.txt", "plain.txt"), "revisionStart", "HEAD", "revisionEnd", "{2020-06-01}"));
            require(lines.size() == 3 && lines.get(1).revision() == 2 && lines.get(1).text().equals("b1"), "lines " + lines);
        });
        check("replacement between blame and cat, explicit HEAD peg", () -> {
            var lines = blame(Path.of(args[1]).resolveSibling("replacing"), wc, Map.of("url", args[4].replace("race.txt", "peg.txt"), "pegRevision", "HEAD", "revisionEnd", "2"));
            require(lines.size() == 3 && lines.get(1).text().equals("q"), "content of another file " + lines);
        });
        check("update between blame and cat", () -> {
            try { matching(blame(updating, wc.resolve("race.txt"), Map.of())); }
            catch (SvnToolException expected) { require(expected.getMessage().contains("changed"), "diagnostic " + expected); }
        });
        for (Map<String, Object> input : List.<Map<String, Object>>of(Map.of("url", args[5]), Map.of())) check("authenticated " + input.keySet(), () -> {
            PROMPTS.set(0);
            var lines = blame(svn, secured.resolve("secret.txt"), input);
            require(lines.size() == 1 && lines.getFirst().text().equals("secret"), "authenticated content " + lines);
            require(PROMPTS.get() == 1, "credentials requested " + PROMPTS.get() + " times");
        });
        if (!FAILURES.isEmpty()) throw new AssertionError(String.join("\n", FAILURES));
        System.out.println("REAL SVN BLAME: LINE SEPARATORS / CONCURRENT COMMIT AND UPDATE / AUTHENTICATION PASSED");
    }

    private static void matching(List<SvnResult.BlameLine> lines) {
        require(!lines.isEmpty(), "annotated lines");
        for (var line : lines) require(line.text().equals("r" + line.revision()), "text and revision differ: " + line);
    }
    private static List<SvnResult.BlameLine> blame(Path executable, Path target, Map<String, Object> input) throws Exception {
        return ((SvnResult.BlameResult) run(executable, "blame", target, input)).lines();
    }
    private static SvnResult run(Path executable, String operation, Path target, Map<String, Object> input) throws Exception {
        SvnCliRuntime.selected = executable;
        Map<String, Object> arguments = new HashMap<>(input);
        arguments.put("path", target.toString());
        var context = new SvnExecutionContext(() -> false, Instant.now().plusSeconds(60), (server, realm) -> {
            PROMPTS.incrementAndGet();
            return new SvnCredentialProvider.Credentials("fixture", "fixture-password".toCharArray());
        }, path -> switch (path.getFileName().toString()) {
            case "utf16.txt" -> StandardCharsets.UTF_16LE;
            case "utf16be.txt" -> StandardCharsets.UTF_16BE;
            case "eucjp.txt" -> Charset.forName("EUC-JP");
            default -> StandardCharsets.UTF_8;
        });
        return new SvnCliBackend(null).execute(new SvnResolvedRequest(SvnRequestParser.parse(operation, arguments), target, List.of()), context);
    }
    private interface Check { void run() throws Exception; }
    private static void check(String name, Check body) {
        try { body.run(); } catch (Exception | AssertionError e) { FAILURES.add(name + ": " + e); }
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
