package jp.updateit.editroom.mcchappy.core;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structured, display-only digest of an approval request: what runs, where,
 * and which permissions it adds. It never decides an approval; the caller's
 * scope checks and the user remain authoritative. Values are bounded one-line
 * strings so a hostile request cannot flood the dialog header.
 */
public record ApprovalSummary(List<Action> actions, String program, String location,
        List<String> extraReads, List<String> extraWrites, boolean network, String reason) {
    public static final int MAX_VALUE_CHARS = 160;
    public static final int MAX_ENTRIES = 8;

    /** kind is the server's command action type: read, listFiles, search or unknown. */
    public record Action(String kind, String target) { }

    private static final Pattern POWERSHELL = Pattern.compile(
            "^\"?[^\"]*\\\\(?:powershell|pwsh)(?:\\.exe)?\"?\\s+(?:-NoProfile\\s+)?-Command\\s+\"(.*)\"$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern POSIX_SHELL = Pattern.compile(
            "^(?:/bin/|/usr/bin/)?(?:ba|z)?sh\\s+-l?c\\s+(['\"])(.*)\\1$", Pattern.DOTALL);

    public ApprovalSummary {
        actions = List.copyOf(actions);
        extraReads = List.copyOf(extraReads);
        extraWrites = List.copyOf(extraWrites);
    }

    /** True when the request asks for more than the thread's sandbox already grants. */
    public boolean elevated() {
        return network || !extraReads.isEmpty() || !extraWrites.isEmpty();
    }

    public static ApprovalSummary command(Map<String, Object> params, Path workspaceRoot) {
        Map<String, Object> safe = params == null ? Map.of() : params;
        ArrayList<Action> actions = new ArrayList<>();
        for (Object raw : JsonValues.array(safe.get("commandActions"))) {
            if (actions.size() >= MAX_ENTRIES) break;
            Map<String, Object> action = JsonValues.object(raw);
            String kind = oneLine(JsonValues.string(action.get("type")));
            if (kind.isEmpty()) continue;
            String path = relative(JsonValues.string(action.get("path")), workspaceRoot);
            String query = oneLine(JsonValues.string(action.get("query")));
            String name = oneLine(JsonValues.string(action.get("name")));
            String target = "search".equals(kind) && !query.isEmpty()
                    ? (path.isEmpty() ? query : query + " @ " + path)
                    : !path.isEmpty() ? path : name;
            actions.add(new Action(kind, target));
        }
        String command = JsonValues.string(safe.get("command"));
        Map<String, Object> additional = JsonValues.object(safe.get("additionalPermissions"));
        Map<String, Object> fileSystem = JsonValues.object(additional.get("fileSystem"));
        Map<String, Object> networkGrant = JsonValues.object(additional.get("network"));
        boolean network = Boolean.TRUE.equals(networkGrant.get("enabled"))
                || !JsonValues.object(safe.get("networkApprovalContext")).isEmpty();
        return new ApprovalSummary(actions, program(command),
                relative(JsonValues.string(safe.get("cwd")), workspaceRoot),
                paths(fileSystem.get("read"), workspaceRoot), paths(fileSystem.get("write"), workspaceRoot),
                network, oneLine(JsonValues.string(safe.get("reason"))));
    }

    /**
     * The command a person would recognise: the script inside a shell wrapper,
     * reduced to one bounded line. The complete command stays in the details.
     */
    static String program(String command) {
        if (command == null) return "";
        String value = command.strip();
        Matcher powershell = POWERSHELL.matcher(value);
        if (powershell.matches()) value = powershell.group(1);
        else {
            Matcher posix = POSIX_SHELL.matcher(value);
            if (posix.matches()) value = posix.group(2);
        }
        return oneLine(value);
    }

    static String relative(String raw, Path workspaceRoot) {
        String value = oneLine(raw);
        if (value.isEmpty() || workspaceRoot == null) return value;
        try {
            Path path = Path.of(raw).toAbsolutePath().normalize();
            Path root = workspaceRoot.toAbsolutePath().normalize();
            if (path.equals(root)) return ".";
            if (PathSecurity.isWithin(root, path)) return oneLine(root.relativize(path).toString());
        } catch (InvalidPathException | SecurityException ignored) {
            // Display the server value as-is; the scope check resolves it separately.
        }
        return value;
    }

    private static List<String> paths(Object raw, Path workspaceRoot) {
        ArrayList<String> result = new ArrayList<>();
        List<Object> values = JsonValues.array(raw);
        for (Object value : values) {
            if (result.size() >= MAX_ENTRIES) {
                result.add("… (+" + (values.size() - MAX_ENTRIES) + ")");
                break;
            }
            String path = relative(JsonValues.string(value), workspaceRoot);
            if (!path.isEmpty()) result.add(path);
        }
        return result;
    }

    static String oneLine(String value) {
        if (value == null) return "";
        String line = value.replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
        if (line.length() <= MAX_VALUE_CHARS) return line;
        int end = MAX_VALUE_CHARS;
        if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
        return line.substring(0, end) + "…";
    }
}
