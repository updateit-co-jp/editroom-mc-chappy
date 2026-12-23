package jp.updateit.editroom.mcchappy.tools.eclipse;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

final class ToolArguments {
    private static final int MAX_ARGUMENTS = 32;
    private static final int MAX_KEY_CHARS = 128;
    private static final int MAX_STRING_CHARS = 4_096;

    private ToolArguments() {
    }

    static Map<String, Object> copy(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return Map.of();
        }
        if (arguments.size() > MAX_ARGUMENTS) {
            throw new IllegalArgumentException(
                    "Too many Eclipse tool arguments (limit " + MAX_ARGUMENTS + ")");
        }
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : arguments.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || key.length() > MAX_KEY_CHARS) {
                throw new IllegalArgumentException("Invalid Eclipse tool argument name");
            }
            Object value = entry.getValue();
            if (value instanceof String text && text.length() > MAX_STRING_CHARS) {
                throw new IllegalArgumentException(
                        "Eclipse tool argument " + key + " exceeds " + MAX_STRING_CHARS + " characters");
            }
            if (value != null && !(value instanceof String)
                    && !(value instanceof Number) && !(value instanceof Boolean)) {
                throw new IllegalArgumentException(
                        "Unsupported Eclipse tool argument type for " + key);
            }
            result.put(key, value);
        }
        return Collections.unmodifiableMap(result);
    }
}
