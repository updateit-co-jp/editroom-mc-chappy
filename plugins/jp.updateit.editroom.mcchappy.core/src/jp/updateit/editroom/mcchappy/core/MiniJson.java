package jp.updateit.editroom.mcchappy.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Small dependency-free JSON parser/writer used to keep the protocol bundle
 * self-contained in OSGi. Values are represented by Map, List, String,
 * BigDecimal, Boolean and null.
 */
public final class MiniJson {
    private static final int MAX_NESTING_DEPTH = 128;
    private static final int MAX_COLLECTION_ENTRIES = 50_000;
    private static final int MAX_TOTAL_VALUES = 200_000;
    private static final int MAX_STRING_CHARS = 64 * 1024 * 1024;
    private MiniJson() {
    }

    public static Object parse(String json) {
        Objects.requireNonNull(json, "json");
        Parser parser = new Parser(json);
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (!parser.isEnd()) {
            throw parser.error("Unexpected trailing characters");
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        Object value = parse(json);
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        return (Map<String, Object>) map;
    }

    public static String stringify(Object value) {
        StringBuilder out = new StringBuilder(256);
        write(value, out, 0, new IdentityHashMap<>(), new WriteBudget());
        return out.toString();
    }

    private static void write(Object value, StringBuilder out, int depth,
            IdentityHashMap<Object, Boolean> containers, WriteBudget budget) {
        if (depth > MAX_NESTING_DEPTH) {
            throw new IllegalArgumentException("JSON nesting exceeds " + MAX_NESTING_DEPTH);
        }
        budget.visit();
        if (value == null) {
            out.append("null");
        } else if (value instanceof String string) {
            requireStringLimit(string);
            writeString(string, out);
        } else if (value instanceof Number || value instanceof Boolean) {
            out.append(value);
        } else if (value instanceof Map<?, ?> map) {
            enterContainer(value, containers);
            try {
                out.append('{');
                boolean first = true;
                int count = 0;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (count++ >= MAX_COLLECTION_ENTRIES) {
                        throw new IllegalArgumentException("JSON object exceeds " + MAX_COLLECTION_ENTRIES + " entries");
                    }
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    String key = String.valueOf(entry.getKey());
                    requireStringLimit(key);
                    writeString(key, out);
                    out.append(':');
                    write(entry.getValue(), out, depth + 1, containers, budget);
                }
                out.append('}');
            } finally {
                containers.remove(value);
            }
        } else if (value instanceof Iterable<?> iterable) {
            enterContainer(value, containers);
            try {
                out.append('[');
                boolean first = true;
                int count = 0;
                for (Object element : iterable) {
                    if (count++ >= MAX_COLLECTION_ENTRIES) {
                        throw new IllegalArgumentException("JSON array exceeds " + MAX_COLLECTION_ENTRIES + " entries");
                    }
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    write(element, out, depth + 1, containers, budget);
                }
                out.append(']');
            } finally {
                containers.remove(value);
            }
        } else if (value.getClass().isArray()) {
            enterContainer(value, containers);
            try {
                out.append('[');
                int length = java.lang.reflect.Array.getLength(value);
                if (length > MAX_COLLECTION_ENTRIES) {
                    throw new IllegalArgumentException("JSON array exceeds " + MAX_COLLECTION_ENTRIES + " entries");
                }
                for (int i = 0; i < length; i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    write(java.lang.reflect.Array.get(value, i), out, depth + 1, containers, budget);
                }
                out.append(']');
            } finally {
                containers.remove(value);
            }
        } else {
            throw new IllegalArgumentException("Unsupported JSON value: " + value.getClass().getName());
        }
    }

    private static void enterContainer(Object value, IdentityHashMap<Object, Boolean> containers) {
        if (containers.put(value, Boolean.TRUE) != null) {
            throw new IllegalArgumentException("Cyclic JSON container");
        }
    }

    private static void requireStringLimit(String value) {
        if (value != null && value.length() > MAX_STRING_CHARS) {
            throw new IllegalArgumentException("JSON string exceeds " + MAX_STRING_CHARS + " characters");
        }
    }

    private static final class WriteBudget {
        private int values;

        private void visit() {
            if (++values > MAX_TOTAL_VALUES) {
                throw new IllegalArgumentException("JSON value count exceeds " + MAX_TOTAL_VALUES);
            }
        }
    }

    private static void writeString(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
            case '"' -> out.append("\\\"");
            case '\\' -> out.append("\\\\");
            case '\b' -> out.append("\\b");
            case '\f' -> out.append("\\f");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> {
                if (c < 0x20) {
                    out.append(String.format("\\u%04x", (int) c));
                } else {
                    out.append(c);
                }
            }
            }
        }
        out.append('"');
    }

    private static final class Parser {
        private final String input;
        private int index;
        private int values;

        private Parser(String input) {
            this.input = input;
        }

        private Object parseValue(int depth) {
            if (++values > MAX_TOTAL_VALUES) {
                throw error("JSON value count exceeds " + MAX_TOTAL_VALUES);
            }
            if (depth > MAX_NESTING_DEPTH) {
                throw error("JSON nesting exceeds " + MAX_NESTING_DEPTH);
            }
            skipWhitespace();
            if (isEnd()) {
                throw error("Unexpected end of input");
            }
            return switch (input.charAt(index)) {
            case '{' -> parseObject(depth + 1);
            case '[' -> parseArray(depth + 1);
            case '"' -> parseString();
            case 't' -> parseLiteral("true", Boolean.TRUE);
            case 'f' -> parseLiteral("false", Boolean.FALSE);
            case 'n' -> parseLiteral("null", null);
            default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            expect('{');
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (consume('}')) {
                return map;
            }
            int count = 0;
            while (true) {
                if (count++ >= MAX_COLLECTION_ENTRIES) {
                    throw error("JSON object exceeds " + MAX_COLLECTION_ENTRIES + " entries");
                }
                skipWhitespace();
                if (isEnd() || input.charAt(index) != '"') {
                    throw error("Expected object key");
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                map.put(key, parseValue(depth));
                skipWhitespace();
                if (consume('}')) {
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> parseArray(int depth) {
            expect('[');
            ArrayList<Object> list = new ArrayList<>();
            skipWhitespace();
            if (consume(']')) {
                return list;
            }
            int count = 0;
            while (true) {
                if (count++ >= MAX_COLLECTION_ENTRIES) {
                    throw error("JSON array exceeds " + MAX_COLLECTION_ENTRIES + " entries");
                }
                list.add(parseValue(depth));
                skipWhitespace();
                if (consume(']')) {
                    return list;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (!isEnd()) {
                char c = input.charAt(index++);
                if (c == '"') {
                    return out.toString();
                }
                if (out.length() >= MAX_STRING_CHARS) {
                    throw error("JSON string exceeds " + MAX_STRING_CHARS + " characters");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (isEnd()) {
                    throw error("Invalid escape sequence");
                }
                char escaped = input.charAt(index++);
                switch (escaped) {
                case '"', '\\', '/' -> out.append(escaped);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> out.append(parseUnicodeEscape());
                default -> throw error("Invalid escape character: " + escaped);
                }
            }
            throw error("Unterminated string");
        }

        private char parseUnicodeEscape() {
            if (index + 4 > input.length()) {
                throw error("Invalid unicode escape");
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(input.charAt(index++), 16);
                if (digit < 0) {
                    throw error("Invalid unicode escape");
                }
                value = (value << 4) | digit;
            }
            return (char) value;
        }

        private Object parseLiteral(String literal, Object value) {
            if (!input.startsWith(literal, index)) {
                throw error("Expected " + literal);
            }
            index += literal.length();
            return value;
        }

        private BigDecimal parseNumber() {
            int start = index;
            consume('-');
            if (consume('0')) {
                // leading zero is complete integer part
            } else {
                consumeDigits();
            }
            if (consume('.')) {
                consumeDigits();
            }
            if (consume('e') || consume('E')) {
                consume('+');
                consume('-');
                consumeDigits();
            }
            if (start == index) {
                throw error("Expected value");
            }
            try {
                return new BigDecimal(input.substring(start, index));
            } catch (NumberFormatException ex) {
                throw error("Invalid number");
            }
        }

        private void consumeDigits() {
            int start = index;
            while (!isEnd() && Character.isDigit(input.charAt(index))) {
                index++;
            }
            if (start == index) {
                throw error("Expected digit");
            }
        }

        private void expect(char expected) {
            skipWhitespace();
            if (isEnd() || input.charAt(index) != expected) {
                throw error("Expected '" + expected + "'");
            }
            index++;
        }

        private boolean consume(char expected) {
            if (!isEnd() && input.charAt(index) == expected) {
                index++;
                return true;
            }
            return false;
        }

        private void skipWhitespace() {
            while (!isEnd()) {
                char c = input.charAt(index);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    index++;
                } else {
                    return;
                }
            }
        }

        private boolean isEnd() {
            return index >= input.length();
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at position " + index);
        }
    }
}
