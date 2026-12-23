package jp.updateit.editroom.mcchappy.core.svn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared schema used both by the model and by the strict runtime parser. */
public final class SvnToolDefinitions {
    private SvnToolDefinitions() { }
    public static Map<String, Map<String, Object>> properties(SvnOperation op) {
        Map<String, Map<String, Object>> p = new LinkedHashMap<>();
        if (op == SvnOperation.COMMIT) {
            p.put("paths", Map.of("type", "array", "items", path(), "minItems", 1, "maxItems", 100));
            p.put("message", Map.of("type", "string", "minLength", 1, "maxLength", 10000));
            return Map.copyOf(p);
        }
        p.put("path", path());
        if (op != SvnOperation.STATUS) {
            p.put("url", Map.of("type", "string", "minLength", 1, "maxLength", 4096,
                    "description", "Optional repository read target: absolute SVN URL or ^/path within the anchor's repository. ^/ means the entire repository, including TRUNK and branches. path remains a local working-copy anchor."));
            p.put("pegRevision", Map.of("type", "string", "pattern", "^(?:[0-9]{1,10}|HEAD|\\{[0-9]{4}-[0-9]{2}-[0-9]{2}\\})$",
                    "description", "For URL targets only: revision identifying a historical path, including deleted/renamed paths. Defaults to the requested operative/end revision or HEAD."));
        }
        String revisions = switch (op) {
            case LOG, BLAME -> "revisionStart revisionEnd";
            case DIFF -> "revisionFrom revisionTo";
            case CAT, INFO, LIST, PROPGET, PROPLIST -> "revision";
            default -> "";
        };
        for (String key : revisions.split(" ")) if (!key.isEmpty()) p.put(key, Map.of("type", "string", "pattern",
                "^(?:[0-9]{1,10}|HEAD|BASE|COMMITTED|PREV|\\{[0-9]{4}-[0-9]{2}-[0-9]{2}\\})$"));
        String flags = switch (op) {
            case LOG -> "verbose stopOnCopy";
            case DIFF -> "summarize ignoreProperties";
            case STATUS -> "verbose showUpdates noIgnore ignoreExternals";
            case LIST -> "verbose";
            case PROPLIST -> "withValues";
            default -> "";
        };
        for (String key : flags.split(" ")) if (!key.isEmpty()) p.put(key, Map.of("type", "boolean"));
        if (op == SvnOperation.LOG) p.put("limit", integer(1, 200));
        if (op == SvnOperation.DIFF) p.put("change", integer(1, Integer.MAX_VALUE));
        if (op == SvnOperation.CAT || op == SvnOperation.BLAME) {
            p.put("startLine", integer(1, Integer.MAX_VALUE)); p.put("maxLines", integer(1, 2000));
        }
        if (List.of(SvnOperation.INFO, SvnOperation.STATUS, SvnOperation.LIST, SvnOperation.PROPGET, SvnOperation.PROPLIST).contains(op))
            p.put("depth", Map.of("type", "string", "enum", List.of("empty", "files", "immediates", "infinity")));
        if (op == SvnOperation.PROPGET) p.put("name", Map.of("type", "string", "pattern", "^[A-Za-z0-9:._-]{1,128}$"));
        return Map.copyOf(p);
    }
    private static Map<String, Object> path() { return Map.of("type", "string", "minLength", 1, "maxLength", 4096,
            "description", "Local workspace path. For repository reads with url, this is a scoped working-copy anchor identifying the repository, not the remote target."); }
    private static Map<String, Object> integer(int min, int max) { return Map.of("type", "integer", "minimum", min, "maximum", max); }
    public static List<String> required(SvnOperation op) {
        return op == SvnOperation.COMMIT ? List.of("paths", "message") : op == SvnOperation.PROPGET ? List.of("path", "name") : List.of("path");
    }
    public static List<Map<String, Object>> definitions() {
        List<Map<String, Object>> functions = new ArrayList<>();
        for (SvnOperation op : SvnOperation.values()) functions.add(Map.of("type", "function", "name", op.toolName(),
                "description", op.readOnly() ? "Read-only SVN " + op.toolName() + (op == SvnOperation.STATUS ? " on a local workspace path."
                        : " on a local working copy or repository URL. path is a scoped local anchor; url selects another branch without checkout/switch. "
                        + (op == SvnOperation.LOG ? "To inspect commit rN across all branches, use url=^/, revisionStart=N, revisionEnd=N, verbose=true."
                        : op == SvnOperation.DIFF ? "To inspect commit rN across all branches, use url=^/ and change=N. URL diffs require change or a revision range."
                        : "Use url and revision to read content outside the checked-out branch."))
                        : "Commit explicit paths only when the user enabled SVN commits in Preferences.",
                "deferLoading", false, "inputSchema", Map.of("type", "object", "properties", properties(op),
                        "required", required(op), "additionalProperties", false)));
        return List.of(Map.of("type", "namespace", "name", SvnOperation.NAMESPACE,
                "description", "Built-in SVN tools. Use these instead of svn, PowerShell or shell commands. "
                        + "Repository reads can use url=^/ or an absolute URL in the local anchor's repository, independent of the checked-out branch. "
                        + "Only commit can modify the repository, with explicit user opt-in; status and commit remain local-only.",
                "tools", List.copyOf(functions)));
    }
}
