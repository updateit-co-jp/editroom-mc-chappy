package jp.updateit.editroom.mcchappy.core.svn;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Runtime validation is authoritative; JSON schemas are only model guidance. */
public final class SvnRequestParser {
    private SvnRequestParser() { }
    public static SvnRequest parse(String tool, Map<String, Object> arguments) throws SvnToolException {
        SvnOperation op = SvnOperation.fromToolName(tool);
        if (op == null) throw new SvnToolException("Unknown SVN operation");
        Map<String, Object> a = arguments == null ? Map.of() : arguments;
        Map<String, Map<String, Object>> schemas = SvnToolDefinitions.properties(op);
        for (String key : SvnToolDefinitions.required(op)) if (!a.containsKey(key)) fail(key);
        for (var entry : a.entrySet()) {
            String key = entry.getKey(); Object v = entry.getValue(); Map<String, Object> schema = schemas.get(key);
            if (schema == null || v == null) fail(key);
            switch ((String) schema.get("type")) {
            case "string" -> {
                if (!(v instanceof String)) fail(key);
                String s = (String) v;
                if (s.isBlank() || s.length() > ((Number) schema.getOrDefault("maxLength", 4096)).intValue()) fail(key);
                for (char c : s.toCharArray()) if ((c < 32 && !(key.equals("message") && (c == '\n' || c == '\r' || c == '\t'))) || c == 127) fail(key);
                if (schema.containsKey("pattern") && !s.matches((String) schema.get("pattern"))) fail(key);
                if (schema.containsKey("enum") && !((List<?>) schema.get("enum")).contains(s)) fail(key);
                if ((key.startsWith("revision") || key.equals("pegRevision")) && s.startsWith("{")) {
                    try { LocalDate.parse(s.substring(1, s.length() - 1)); }
                    catch (java.time.DateTimeException e) { fail(key); }
                }
                if (key.equals("path")) validatePath(s);
                if (key.equals("url")) SvnRepositoryTarget.validate(s);
            }
            case "integer" -> {
                if (!(v instanceof Number)) fail(key);
                try {
                    long n = new BigDecimal(v.toString()).longValueExact();
                    if (n < ((Number) schema.get("minimum")).longValue() || n > ((Number) schema.get("maximum")).longValue()) fail(key);
                } catch (ArithmeticException | NumberFormatException e) { fail(key); }
            }
            case "boolean" -> { if (!(v instanceof Boolean)) fail(key); }
            case "array" -> {
                if (!(v instanceof List<?>)) fail(key);
                List<?> list = (List<?>) v;
                if (list.isEmpty() || list.size() > 100) fail(key);
                for (Object item : list) { if (!(item instanceof String)) fail(key); validatePath((String) item); }
            }
            default -> fail(key);
            }
        }
        boolean range = a.containsKey("revisionFrom") || a.containsKey("revisionTo");
        if (a.containsKey("pegRevision") && !a.containsKey("url")) fail("pegRevision requires url");
        if (a.containsKey("url")) {
            for (String key : List.of("revision", "revisionStart", "revisionEnd", "revisionFrom", "revisionTo"))
                if (List.of("BASE", "COMMITTED", "PREV").contains(a.getOrDefault(key, ""))) fail("URL reads require repository revisions, not working-copy keywords");
            if (op == SvnOperation.DIFF && !range && !a.containsKey("change")) fail("URL diff requires change or revisionFrom/revisionTo");
        }
        if (op == SvnOperation.DIFF && ((range && (a.containsKey("change") || !a.containsKey("revisionFrom") || !a.containsKey("revisionTo")))
                || (bool(a,"summarize") && !range && !a.containsKey("change")))) fail("diff revision combination");
        List<String> paths = op == SvnOperation.COMMIT ? ((List<?>) a.get("paths")).stream().map(String.class::cast).toList() : List.of();
        return new SvnRequest(op, str(a,"path"), paths, str(a,"revision"), str(a,"revisionStart"), str(a,"revisionEnd"),
                str(a,"revisionFrom"), str(a,"revisionTo"), a.containsKey("change") ? ((Number)a.get("change")).longValue() : null,
                integer(a,"limit",20), str(a,"depth"), str(a,"name"), str(a,"message"), bool(a,"verbose"), bool(a,"stopOnCopy"),
                bool(a,"summarize"), bool(a,"ignoreProperties"), bool(a,"showUpdates"), bool(a,"noIgnore"), bool(a,"ignoreExternals"),
                bool(a,"withValues"), integer(a,"startLine",1), integer(a,"maxLines",400), str(a,"url"), str(a,"pegRevision"));
    }
    private static String str(Map<String,Object> a,String k) { return (String)a.get(k); }
    private static boolean bool(Map<String,Object> a,String k) { return Boolean.TRUE.equals(a.get(k)); }
    private static int integer(Map<String,Object> a,String k,int d) { return a.containsKey(k) ? ((Number)a.get(k)).intValue() : d; }
    private static void validatePath(String s) throws SvnToolException {
        if (s.contains("://") || s.startsWith("^/") || s.regionMatches(true,0,"file:",0,5))
            throw new SvnToolException("Invalid SVN argument: path must be a scoped local working-copy anchor; put repository targets in url");
        if (s.isBlank() || s.length() > 4096 || s.startsWith("-")) fail("path");
        for (char c : s.toCharArray()) if (c < 32 || c == 127) fail("path");
    }
    private static void fail(String key) throws SvnToolException { throw new SvnToolException("Invalid or unsupported SVN argument: " + key); }
}
