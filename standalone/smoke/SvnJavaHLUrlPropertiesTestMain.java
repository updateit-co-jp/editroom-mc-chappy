package jp.updateit.editroom.mcchappy.svn.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import jp.updateit.editroom.mcchappy.core.svn.*;
import jp.updateit.editroom.subclipse.javahl.AnnotationClient;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import org.tigris.subversion.svnclientadapter.SVNRevision;
import org.tigris.subversion.svnclientadapter.SVNUrl;
import org.tigris.subversion.svnclientadapter.utils.Depth;
import org.w3c.dom.Element;
import javax.xml.parsers.DocumentBuilderFactory;

/** A real JavaHL adapter through the product bridge; only Eclipse's bundle lifecycle is isolated. */
public final class SvnJavaHLUrlPropertiesTestMain {
    private static final Pattern PROPERTY = Pattern.compile("^(Added|Deleted|Modified): (test:[^ ]+)$");
    private SvnJavaHLUrlPropertiesTestMain() { }
    public static void main(String[] args) throws Exception {
        Path wc = Path.of(args[0]), fixture = wc.getParent();
        String root = args[1];
        AnnotationClient adapter = new AnnotationClient();
        Platform.install(new Bundle());
        jp.updateit.subclipse.core.SVNProviderPlugin.client = adapter;
        SubclipseBackend backend = new SubclipseBackend();
        require(backend.availability().available(), "native JavaHL unavailable");
        System.out.println("REAL JavaHL " + adapter.getNativeLibraryVersionString());
        int oneSided = 0, marked = 0;
        for (var row : adapter.diffSummarize(new SVNUrl(root), SVNRevision.HEAD,
                new SVNRevision.Number(2), new SVNRevision.Number(3), Depth.infinity, false)) {
            String kind = row.getDiffKind().toString();
            if (kind.equals("added") || kind.equals("deleted")) {
                oneSided++;
                if (row.propsChanged()) marked++;
            }
        }
        System.out.println("Native summary: " + marked + " of " + oneSided + " added/deleted nodes have propsChanged");
        require(oneSided == 8, "fixture must contain eight added/deleted nodes");
        String patch = ((SvnResult.DiffResult) run(backend, wc, false, false)).unifiedDiff();
        Map<String, List<String>> expected = sections(Files.readString(fixture.resolve("cli.patch")), root);
        Map<String, List<String>> actual = sections(patch, root);
        require(expected.equals(actual), "property names/directions/values differ: CLI=" + expected + ", JavaHL=" + actual + "\n" + patch);
        require(expected.size() == 9, "fixture must have nine distinct property changes: " + expected);
        require(patch.contains("-original") && patch.contains("+original")
                && patch.contains("-plain") && patch.contains("+new plain"), "text changes must remain visible");
        String noProps = ((SvnResult.DiffResult) run(backend, wc, false, true)).unifiedDiff();
        require(sections(noProps, root).isEmpty() && !noProps.contains("Property changes on:")
                && noProps.contains("-original") && noProps.contains("+original"), "ignoreProperties must preserve content only");
        for (boolean ignore : List.of(false, true)) {
            var summary = (SvnResult.SummaryResult) run(backend, wc, true, ignore);
            Map<String,String> rows = new TreeMap<>();
            for (var item : summary.items()) rows.put(relative(item.path(), root),
                    item.kind() + ":" + item.propertiesChanged());
            var doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(fixture.resolve(ignore ? "cli-no-props.xml" : "cli-summary.xml").toFile());
            var entries = doc.getElementsByTagName("path");
            Map<String,String> cli = new TreeMap<>();
            for (int i = 0; i < entries.getLength(); i++) {
                Element entry = (Element) entries.item(i);
                String item = entry.getAttribute("item");
                char kind = item.equals("none") ? ' ' : Character.toUpperCase(item.charAt(0));
                cli.put(relative(entry.getTextContent(), root), kind + ":" + entry.getAttribute("props").equals("modified"));
            }
            require(cli.equals(rows), "summary differs, ignoreProperties=" + ignore + ": CLI=" + cli + ", JavaHL=" + rows);
        }
        System.out.println("PASS URL property patches: added/deleted files, directories, children, empty properties, property-only and plain nodes; CLI summary and ignoreProperties");
    }
    private static SvnResult run(SubclipseBackend backend, Path wc, boolean summarize, boolean ignore) throws Exception {
        var request = SvnRequestParser.parse("diff", Map.of("path", wc.toString(), "url", "^/",
                "revisionFrom", "2", "revisionTo", "3", "summarize", summarize, "ignoreProperties", ignore));
        return backend.executeWithLabel(new SvnResolvedRequest(request, wc, List.of()),
                new SvnExecutionContext(() -> false, Instant.now().plusSeconds(30), null, path -> StandardCharsets.UTF_8)).result();
    }
    /** Compare property additions/deletions, empty properties and values, not patch formatting. */
    private static Map<String,List<String>> sections(String patch, String root) {
        Map<String,List<String>> result = new TreeMap<>();
        String path = null, prop = null;
        for (String line : patch.lines().toList()) {
            if (line.startsWith("Index: ") || line.startsWith("--- file:") || line.startsWith("Added: file:") || line.startsWith("Deleted: file:")) {
                path = null; prop = null;
            } else if (line.startsWith("Property changes on: ")) {
                path = relative(line.substring("Property changes on: ".length()), root);
                prop = null;
            } else if (path != null) {
                var match = PROPERTY.matcher(line);
                if (match.matches()) {
                    prop = path + "|" + match.group(1) + "|" + match.group(2);
                    result.put(prop, new java.util.ArrayList<>());
                } else if (prop != null && (line.startsWith("-") || line.startsWith("+"))
                        && !line.startsWith("--- ") && !line.startsWith("+++ ")) result.get(prop).add(line);
            }
        }
        return result;
    }
    private static String relative(String path, String root) {
        String prefix = root + "/";
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }
    private static void require(boolean value, String error) { if (!value) throw new AssertionError(error); }
}
