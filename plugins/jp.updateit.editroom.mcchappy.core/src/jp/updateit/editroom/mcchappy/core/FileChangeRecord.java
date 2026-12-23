package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Small, immutable conversation metadata. Large diff payloads stay out of the SWT model. */
public record FileChangeRecord(String itemId, List<File> files) {
    public FileChangeRecord {
        files = files == null ? List.of() : List.copyOf(files);
    }

    public record File(String path, String kind) {
        public String marker() {
            return switch (kind == null ? "" : kind.toLowerCase(Locale.ROOT)) {
            case "add", "added", "create" -> "A";
            case "delete", "deleted", "remove" -> "D";
            default -> "M";
            };
        }
    }

    /** Supports both older string kinds and the tagged PatchChangeKind protocol object. */
    public static String kind(Object raw) {
        if (raw instanceof String value) return value;
        String type = JsonValues.string(JsonValues.object(raw).get("type"));
        return type == null ? "update" : type;
    }

    /** A move changes two filesystem paths; keep both in A/D/M summaries and approvals. */
    public static String movePath(Object raw) {
        if (!"update".equals(kind(raw))) return null;
        Map<String, Object> value = JsonValues.object(raw);
        String path = JsonValues.string(value.containsKey("move_path") ? value.get("move_path") : value.get("movePath"));
        return path == null || path.isBlank() ? null : path;
    }

    public static List<File> filesFromChange(Map<String, Object> change) {
        String path = JsonValues.string(change.get("path"));
        if (path == null || path.isBlank()) return List.of();
        String moved = movePath(change.get("kind"));
        if (moved != null && !TurnFileChanges.pathKey(path).equals(TurnFileChanges.pathKey(moved))) {
            return List.of(new File(path, "delete"), new File(moved, "add"));
        }
        return List.of(new File(path, kind(change.get("kind"))));
    }

    public static FileChangeRecord fromItem(Map<String, Object> item) {
        if (!"fileChange".equals(JsonValues.string(item.get("type")))) return null;
        String status = JsonValues.string(item.get("status"));
        if (status != null && !"completed".equals(status)) return null;
        ArrayList<File> files = new ArrayList<>();
        for (Object raw : JsonValues.array(item.get("changes"))) {
            Map<String, Object> change = JsonValues.object(raw);
            files.addAll(filesFromChange(change));
        }
        return files.isEmpty() ? null : new FileChangeRecord(JsonValues.string(item.get("id")), files);
    }

    public String summary() {
        StringBuilder out = new StringBuilder();
        for (File file : files) {
            if (!out.isEmpty()) out.append('\n');
            out.append(file.marker()).append(' ').append(file.path());
        }
        return out.toString();
    }
}
