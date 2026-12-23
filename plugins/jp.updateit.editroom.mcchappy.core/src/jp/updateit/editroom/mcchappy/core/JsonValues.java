package jp.updateit.editroom.mcchappy.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class JsonValues {
    private JsonValues() {
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Collections.emptyMap();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> array(Object value) {
        if (value instanceof List<?> list) {
            return (List<Object>) list;
        }
        return List.of();
    }

    /**
     * Returns an unmodifiable shallow copy while preserving JSON null values.
     * Map.copyOf cannot be used for protocol payloads because Codex legitimately
     * emits optional fields with explicit null values.
     */
    public static Map<String, Object> immutableObject(Object value) {
        Map<String, Object> source = object(value);
        if (source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /**
     * Returns an unmodifiable shallow copy while preserving JSON null elements.
     * List.copyOf rejects null elements even though JSON arrays may contain them.
     */
    public static List<Object> immutableArray(Object value) {
        List<Object> source = array(value);
        if (source.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(new ArrayList<>(source));
    }

    public static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    public static long longValue(Object value) {
        if (value instanceof BigDecimal number) {
            return number.longValueExact();
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    public static long longValueOrDefault(Object value, long defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            return longValue(value);
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    public static double doubleValueOrDefault(Object value, double defaultValue) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            return defaultValue;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    public static boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool.booleanValue();
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    public static Object first(Map<String, Object> map, String... names) {
        for (String name : names) {
            Object value = map.get(name);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    public static String nestedString(Map<String, Object> map, String... path) {
        Object value = map;
        for (String key : path) {
            if (!(value instanceof Map<?, ?> current)) {
                return null;
            }
            value = current.get(key);
        }
        return string(value);
    }
}
