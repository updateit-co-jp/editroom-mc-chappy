package jp.updateit.editroom.mcchappy.svn.cli;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import jp.updateit.editroom.mcchappy.core.svn.*;

/** V2 working copy reads trunk-only commits, deleted files and renamed history without switching. */
public final class SvnRepositoryReadTestMain {
    private SvnRepositoryReadTestMain() { }
    public static void main(String[] args) throws Exception {
        SvnCliRuntime.selected = Path.of(args[0]).toAbsolutePath();
        Path anchor = Path.of(args[1]).toAbsolutePath();
        String root = Path.of(args[2]).toUri().toString(); if (root.endsWith("/")) root = root.substring(0, root.length() - 1);
        SvnCliBackend backend = new SvnCliBackend(null);
        var context = new SvnExecutionContext(() -> false, Instant.now().plusSeconds(60),
                (server, realm) -> { throw new SvnToolException("Unexpected authentication"); }, p -> StandardCharsets.UTF_8);
        String encodedFile = new URI(null, null, "/trunk/日本語 a@b.txt", null).toASCIIString();
        byte[] before = Files.readAllBytes(anchor.resolve("日本語 a@b.txt"));
        var local = (SvnResult.LogResult) run(backend, context, anchor, "log", Map.of("revisionStart", "3", "revisionEnd", "3"));
        require(local.entries().isEmpty(), "V2 must not contain trunk-only r3");
        var log = (SvnResult.LogResult) run(backend, context, anchor, "log", Map.of("url", "^/", "revisionStart", "3", "revisionEnd", "3", "verbose", true));
        require(log.entries().size() == 1 && log.entries().getFirst().revision() == 3 && log.entries().getFirst().message().equals("trunk-only r3 change"), "repository-wide revision log");
        require(log.entries().getFirst().changedPaths().stream().anyMatch(p -> p.action() == 'D' && p.path().equals("/trunk/deleted.txt")), "deleted changed path");
        var diff = (SvnResult.DiffResult) run(backend, context, anchor, "diff", Map.of("url", "^/", "change", 3));
        require(diff.unifiedDiff().contains("-trunk before") && diff.unifiedDiff().contains("+trunk after r3")
                && diff.unifiedDiff().contains("historical deleted content") && diff.unifiedDiff().contains("added in r3"), "full commit patch across branches");
        var summary = (SvnResult.SummaryResult) run(backend, context, anchor, "diff", Map.of("url", "^/trunk", "change", 3, "summarize", true));
        require(summary.items().size() == 3, "commit diff summary");
        var textSummary = (SvnResult.SummaryResult) run(backend, context, anchor, "diff", Map.of("url", "^/trunk", "change", 3, "summarize", true, "ignoreProperties", true));
        require(textSummary.items().size() == 3 && textSummary.items().stream().noneMatch(SvnResult.SummaryItem::propertiesChanged), "summary ignores property changes");
        var cat = (SvnResult.TextResult) run(backend, context, anchor, "cat", Map.of("url", root + encodedFile, "revision", "3"));
        require(cat.text().equals("trunk after r3\n"), "absolute historical URL with spaces/unicode/@");
        var rawSpace = (SvnResult.TextResult) run(backend, context, anchor, "cat", Map.of("url", "^/trunk/日本語 a@b.txt", "revision", "3"));
        require(rawSpace.text().equals(cat.text()), "literal spaces in repository-relative URL");
        var deleted = (SvnResult.TextResult) run(backend, context, anchor, "cat", Map.of("url", "^/trunk/deleted.txt", "revision", "1"));
        require(deleted.text().equals("historical deleted content\n"), "deleted path without a HEAD counterpart");
        var renamed = (SvnResult.TextResult) run(backend, context, anchor, "cat", Map.of("url", "^/trunk/renamed.txt", "revision", "1", "pegRevision", "4"));
        require(renamed.text().equals("trunk before\n"), "explicit peg revision must trace rename");
        var info = (SvnResult.InfoResult) run(backend, context, anchor, "info", Map.of("url", "^/trunk", "revision", "3", "depth", "infinity"));
        require(info.entries().size() == 3 && info.entries().stream().noneMatch(e -> e.workingCopyRoot() != null), "recursive historical URL metadata");
        var list = (SvnResult.ListResult) run(backend, context, anchor, "list", Map.of("url", "^/trunk", "revision", "3"));
        require(list.entries().size() == 2 && list.entries().stream().anyMatch(e -> e.path().equals("added.txt")), "historical URL list");
        var blame = (SvnResult.BlameResult) run(backend, context, anchor, "blame", Map.of("url", "^" + encodedFile, "revisionEnd", "3"));
        require(blame.lines().size() == 1 && blame.lines().getFirst().revision() == 3 && blame.lines().getFirst().text().equals("trunk after r3"), "historical blame and matching remote content");
        for (String operation : List.of("propget", "proplist")) {
            Map<String,Object> properties = new HashMap<>(Map.of("url", "^" + encodedFile, "revision", "3"));
            if (operation.equals("propget")) properties.put("name", "test:property"); else properties.put("withValues", true);
            var props = (SvnResult.PropListResult) run(backend, context, anchor, operation, properties);
            require(props.properties().size() == 1 && props.properties().getFirst().value().equals("after"), "historical " + operation);
        }
        for (String outside : List.of("https://unrelated.invalid/repo", root + "-other/trunk", "file:///unrelated/repository")) {
            try { run(backend, context, anchor, "log", Map.of("url", outside)); throw new AssertionError("unrelated repository accepted"); }
            catch (SvnToolException expected) { require(expected.getMessage().contains("repository"), "unrelated repository diagnostic"); }
        }
        require(Arrays.equals(before, Files.readAllBytes(anchor.resolve("日本語 a@b.txt"))), "URL reads changed the V2 working file");
        System.out.println("REAL SVN REPOSITORY READS: V2 ANCHOR / TRUNK COMMIT / FULL PATCH / DELETED AND RENAMED PATHS / SAME-REPOSITORY GUARD PASSED");
    }
    private static SvnResult run(SvnCliBackend backend, SvnExecutionContext context, Path anchor, String operation, Map<String,Object> values) throws Exception {
        Map<String,Object> arguments = new HashMap<>(values); arguments.put("path", anchor.toString());
        return backend.execute(new SvnResolvedRequest(SvnRequestParser.parse(operation, arguments), anchor, List.of()), context);
    }
    private static void require(boolean value, String label) { if (!value) throw new AssertionError(label); }
}
