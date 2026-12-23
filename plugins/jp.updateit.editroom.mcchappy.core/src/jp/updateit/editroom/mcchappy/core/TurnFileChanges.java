package jp.updateit.editroom.mcchappy.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One user turn, not one apply_patch invocation. No workspace reads. */
public final class TurnFileChanges {
    public static final String SUMMARY_ID = "__codex_turn_changes__";
    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*");
    private TurnFileChanges() { }

    public static String pathKey(String path) {
        try { return Path.of(path).normalize().toString(); }
        catch (InvalidPathException error) { return path; }
    }

    public static FileChangeRecord summarize(Collection<FileChangeRecord> operations) {
        LinkedHashMap<String, FileChangeRecord.File> files = new LinkedHashMap<>();
        for (FileChangeRecord operation : operations) {
            if (operation == null) continue;
            for (FileChangeRecord.File file : operation.files()) {
                String key = pathKey(file.path());
                FileChangeRecord.File first = files.get(key);
                String kind = first == null ? file.kind() : "D".equals(file.marker()) ? "delete"
                        : "A".equals(first.marker()) ? "add" : "update";
                files.put(key, new FileChangeRecord.File(file.path(), kind));
            }
        }
        return new FileChangeRecord(SUMMARY_ID, List.copyOf(files.values()));
    }

    public static FileChangeRecord fromTurn(Map<String, Object> turn) {
        ArrayList<FileChangeRecord> operations = new ArrayList<>();
        for (Object raw : JsonValues.array(turn.get("items"))) {
            FileChangeRecord files = FileChangeRecord.fromItem(JsonValues.object(raw));
            if (files != null) operations.add(files);
        }
        return summarize(operations);
    }

    public record Patch(String path, String kind, String diff) { }

    /** Split an aggregate turn diff without mistaking header-looking source lines for paths. */
    public static List<Patch> splitDiff(String diff) {
        if (diff == null || diff.isBlank()) return List.of();
        ArrayList<Patch> result = new ArrayList<>();
        String[] lines = diff.split("\n", -1);
        StringBuilder section = new StringBuilder();
        String oldPath = null, newPath = null, fallbackPath = null;
        boolean added = false, deleted = false;
        boolean oldHeader = false, newHeader = false;
        long oldRemaining = 0, newRemaining = 0;
        for (String raw : lines) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.startsWith("diff --git ")) {
                addPatch(result, oldPath, newPath, fallbackPath, added, deleted, section.toString());
                section.setLength(0);
                oldPath = null; newPath = null; added = false; deleted = false;
                oldHeader = false; newHeader = false;
                oldRemaining = 0; newRemaining = 0;
                String namesText = line.substring(11);
                List<String> names = gitNames(namesText);
                fallbackPath = names.size() >= 2 ? stripPrefix(names.get(1), "b/") : null;
                // Git does not always quote spaces, e.g. an empty added file has
                // only diff/new-mode/index headers and no ---/+++ path headers.
                if (!namesText.startsWith("\"")) {
                    for (int at = namesText.indexOf(" b/"); at >= 0; at = namesText.indexOf(" b/", at + 1)) {
                        String candidate = namesText.substring(at + 3);
                        fallbackPath = candidate;
                        if (stripPrefix(namesText.substring(0, at), "a/").equals(candidate)) break;
                    }
                }
            } else if (oldRemaining == 0 && newRemaining == 0
                    && line.startsWith("--- ") && oldHeader && newHeader) {
                // Plain concatenated unified diffs (without diff --git).
                addPatch(result, oldPath, newPath, fallbackPath, added, deleted, section.toString());
                section.setLength(0); newPath = null; fallbackPath = null; added = false; deleted = false;
                oldHeader = false; newHeader = false;
            }
            if (oldRemaining == 0 && newRemaining == 0) {
                if (line.startsWith("--- ")) { oldPath = headerPath(line.substring(4), "a/"); oldHeader = true; }
                else if (line.startsWith("+++ ")) { newPath = headerPath(line.substring(4), "b/"); newHeader = true; }
                else if (line.startsWith("new file mode ")) added = true;
                else if (line.startsWith("deleted file mode ")) deleted = true;
                else if (line.startsWith("rename to ")) newPath = unquote(line.substring(10));
                else if (line.startsWith("rename from ")) oldPath = unquote(line.substring(12));
            }
            Matcher hunk = HUNK.matcher(line);
            if (hunk.matches()) {
                try {
                    oldRemaining = hunk.group(2) == null ? 1 : Long.parseLong(hunk.group(2));
                    newRemaining = hunk.group(4) == null ? 1 : Long.parseLong(hunk.group(4));
                } catch (NumberFormatException malformed) {
                    // Invalid counters cannot turn header-like content into new files.
                    oldRemaining = Long.MAX_VALUE; newRemaining = Long.MAX_VALUE;
                }
            } else if (oldRemaining > 0 || newRemaining > 0) {
                if (line.startsWith(" ")) { oldRemaining = Math.max(0, oldRemaining - 1); newRemaining = Math.max(0, newRemaining - 1); }
                else if (line.startsWith("-")) oldRemaining = Math.max(0, oldRemaining - 1);
                else if (line.startsWith("+")) newRemaining = Math.max(0, newRemaining - 1);
            }
            section.append(raw).append('\n');
        }
        addPatch(result, oldPath, newPath, fallbackPath, added, deleted, section.toString());
        return List.copyOf(result);
    }

    private static void addPatch(List<Patch> result, String oldPath, String newPath,
            String fallback, boolean added, boolean deleted, String diff) {
        if (oldPath != null && newPath != null && !"/dev/null".equals(oldPath) && !"/dev/null".equals(newPath)
                && !pathKey(oldPath).equals(pathKey(newPath))) {
            // Rename hunks compare different filenames. They do not prove the
            // complete deletion/addition of either path; use verified operation
            // snapshots when available, while retaining both metadata entries.
            result.add(new Patch(oldPath, "delete", ""));
            result.add(new Patch(newPath, "add", ""));
            return;
        }
        String path = newPath != null && !"/dev/null".equals(newPath) ? newPath
                : oldPath != null && !"/dev/null".equals(oldPath) ? oldPath : fallback;
        if (path == null || path.isBlank()) return;
        String kind = added || "/dev/null".equals(oldPath) ? "add"
                : deleted || "/dev/null".equals(newPath) ? "delete" : "update";
        result.add(new Patch(path, kind, diff));
    }

    private static String headerPath(String value, String prefix) {
        String name = value.startsWith("\"") ? gitNames(value).stream().findFirst().orElse(value)
                : value.split("\t", 2)[0];
        return stripPrefix(name, prefix);
    }

    private static String stripPrefix(String value, String prefix) {
        return value.startsWith(prefix) ? value.substring(prefix.length()) : value;
    }

    private static String unquote(String value) {
        return value.startsWith("\"") ? gitNames(value).stream().findFirst().orElse(value) : value;
    }

    /** Git C-quoted paths include octal UTF-8 bytes, not Java unicode escapes. */
    private static List<String> gitNames(String value) {
        ArrayList<String> names = new ArrayList<>();
        int index = 0;
        while (index < value.length()) {
            while (index < value.length() && Character.isWhitespace(value.charAt(index))) index++;
            if (index >= value.length()) break;
            if (value.charAt(index) != '"') {
                int start = index;
                while (index < value.length() && !Character.isWhitespace(value.charAt(index))) index++;
                names.add(value.substring(start, index));
                continue;
            }
            index++;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (index < value.length() && value.charAt(index) != '"') {
                char ch = value.charAt(index++);
                if (ch == '\\' && index < value.length()) {
                    ch = value.charAt(index++);
                    if (ch >= '0' && ch <= '7') {
                        int octal = ch - '0';
                        for (int n = 1; n < 3 && index < value.length(); n++) {
                            char digit = value.charAt(index);
                            if (digit < '0' || digit > '7') break;
                            octal = octal * 8 + digit - '0'; index++;
                        }
                        bytes.write(octal); continue;
                    }
                    ch = switch (ch) { case 't' -> '\t'; case 'n' -> '\n'; case 'r' -> '\r'; default -> ch; };
                }
                String characters = Character.isHighSurrogate(ch) && index < value.length()
                        && Character.isLowSurrogate(value.charAt(index))
                        ? new String(new char[] { ch, value.charAt(index++) }) : String.valueOf(ch);
                bytes.writeBytes(characters.getBytes(StandardCharsets.UTF_8));
            }
            if (index < value.length()) index++;
            names.add(bytes.toString(StandardCharsets.UTF_8));
        }
        return names;
    }
}
