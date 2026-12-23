package jp.updateit.editroom.mcchappy.ui;

import java.util.List;

/** The common on-disk representation of workspace and thread project selections. */
final class WorkingProjectNames {
    private WorkingProjectNames() { }

    static String encode(List<String> names) {
        if (names == null || names.isEmpty()) {
            return "";
        }
        return String.join("\n", names.stream().filter(name -> name != null && !name.isBlank()).distinct().sorted().toList());
    }

    static List<String> decode(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return value.lines().map(String::trim).filter(name -> !name.isEmpty()).distinct().sorted().toList();
    }
}
