package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.JsonValues;

/** Parses and serializes Codex request_user_input payloads. */
final class RequestUserInputSupport {
    private static final String ITEM_METHOD = "item/tool/requestUserInput";
    private static final String LEGACY_METHOD = "tool/requestUserInput";
    private static final String USER_NOTE_PREFIX = "user_note: ";
    private static final int MAX_QUESTIONS = 8;
    private static final int MAX_OPTIONS_PER_QUESTION = 12;
    private static final int MAX_ID_CHARS = 256;
    private static final int MAX_HEADER_CHARS = 160;
    private static final int MAX_QUESTION_CHARS = 2_000;
    private static final int MAX_OPTION_LABEL_CHARS = 240;
    private static final int MAX_OPTION_DESCRIPTION_CHARS = 1_000;
    private static final int MAX_FREE_FORM_ANSWER_CHARS = 8_000;

    record Option(String label, String description) {
        Option {
            label = requireText(bounded(label, MAX_OPTION_LABEL_CHARS), "option label");
            description = bounded(description == null ? "" : description, MAX_OPTION_DESCRIPTION_CHARS);
        }
    }

    record Question(String id, String header, String question, boolean otherAllowed, boolean secret,
            List<Option> options) {
        Question {
            id = boundedIdentifier(requireText(bounded(id, MAX_ID_CHARS), "question id"), MAX_ID_CHARS);
            header = bounded(header == null || header.isBlank() ? id : header, MAX_HEADER_CHARS).trim();
            question = requireText(bounded(question, MAX_QUESTION_CHARS), "question text");
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    record Request(List<Question> questions, long autoResolutionMillis, boolean blocking) {
        Request {
            questions = questions == null ? List.of() : List.copyOf(questions);
            if (questions.isEmpty()) {
                throw new IllegalArgumentException("request_user_input must contain at least one question");
            }
            autoResolutionMillis = Math.max(0L, autoResolutionMillis);
        }

        Request(List<Question> questions, long autoResolutionMillis) {
            this(questions, autoResolutionMillis, true);
        }
    }

    private RequestUserInputSupport() {
    }

    static boolean handles(String method) {
        return ITEM_METHOD.equals(method) || LEGACY_METHOD.equals(method);
    }

    static Request parse(Map<String, Object> params) {
        if (params == null) {
            throw new IllegalArgumentException("request_user_input params are missing");
        }
        ArrayList<Question> questions = new ArrayList<>();
        for (Object rawQuestion : JsonValues.array(params.get("questions"))) {
            if (questions.size() >= MAX_QUESTIONS) {
                break;
            }
            Map<String, Object> value = JsonValues.object(rawQuestion);
            ArrayList<Option> options = new ArrayList<>();
            for (Object rawOption : JsonValues.array(value.get("options"))) {
                if (options.size() >= MAX_OPTIONS_PER_QUESTION) {
                    break;
                }
                Map<String, Object> option = JsonValues.object(rawOption);
                String label = JsonValues.string(option.get("label"));
                if (label == null || label.isBlank()) {
                    continue;
                }
                options.add(new Option(label, nullToEmpty(JsonValues.string(option.get("description")))));
            }
            questions.add(new Question(
                    JsonValues.string(value.get("id")),
                    JsonValues.string(value.get("header")),
                    JsonValues.string(value.get("question")),
                    JsonValues.booleanValue(value.get("isOther")),
                    JsonValues.booleanValue(value.get("isSecret")),
                    options));
        }
        return new Request(questions,
                JsonValues.longValueOrDefault(params.get("autoResolutionMs"), 0L),
                !(params.get("isBlocking") instanceof Boolean blocking) || blocking);
    }

    static Map<String, Object> response(Map<String, List<String>> answers) {
        LinkedHashMap<String, Object> values = new LinkedHashMap<>();
        if (answers != null) {
            answers.forEach((id, answerValues) -> {
                if (id == null || id.isBlank() || answerValues == null || answerValues.isEmpty()) {
                    return;
                }
                List<String> normalized = answerValues.stream()
                        .filter(value -> value != null && !value.isBlank())
                        .map(String::trim)
                        .toList();
                if (!normalized.isEmpty()) {
                    values.put(id, Map.of("answers", normalized));
                }
            });
        }
        Map<String, Object> normalized = Collections.unmodifiableMap(values);
        return Map.of("answers", normalized);
    }

    static String displayAnswers(Request request, Map<String, Object> response) {
        if (request == null || response == null) return "";
        Map<String, Object> answers = JsonValues.object(response.get("answers"));
        StringBuilder text = new StringBuilder();
        for (Question question : request.questions()) {
            List<Object> values = JsonValues.array(JsonValues.object(answers.get(question.id())).get("answers"));
            if (values.isEmpty()) continue;
            if (!text.isEmpty()) text.append('\n');
            if (request.questions().size() > 1) text.append(question.header()).append(": ");
            if (question.secret()) {
                text.append("[redacted]");
            } else {
                boolean first = true;
                for (Object raw : values) {
                    String answer = JsonValues.string(raw);
                    if (answer != null) {
                        if (!first) text.append("; ");
                        text.append(isFreeFormAnswer(answer) ? freeFormValue(answer) : answer);
                        first = false;
                    }
                }
            }
        }
        return text.toString();
    }

    static Map<String, Object> emptyResponse() {
        return Map.of("answers", Map.of());
    }

    static String freeFormAnswer(String value) {
        String boundedValue = bounded(value, MAX_FREE_FORM_ANSWER_CHARS);
        String normalized = requireText(boundedValue, "free-form answer");
        return USER_NOTE_PREFIX + normalized;
    }

    static boolean isFreeFormAnswer(String value) {
        return value != null && value.startsWith(USER_NOTE_PREFIX);
    }

    static String freeFormValue(String value) {
        return isFreeFormAnswer(value) ? value.substring(USER_NOTE_PREFIX.length()) : "";
    }

    static boolean shouldAutoAdvanceOption(String label) {
        if (label == null || label.isBlank()) {
            return false;
        }
        String normalized = label.strip().toLowerCase(java.util.Locale.ROOT);
        return !"none".equals(normalized)
                && !"none of the above".equals(normalized)
                && !"no selection".equals(normalized)
                && !"other".equals(normalized)
                && !"なし".equals(normalized)
                && !"該当なし".equals(normalized)
                && !"選択しない".equals(normalized)
                && !"その他".equals(normalized);
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String bounded(String value, int limit) {
        String safe = value == null ? "" : value;
        int safeLimit = Math.max(1, limit);
        if (safe.length() <= safeLimit) {
            return safe;
        }
        return safe.substring(0, safeLimit - 1).stripTrailing() + "…";
    }

    private static String boundedIdentifier(String value, int limit) {
        String safe = value == null ? "" : value;
        int safeLimit = Math.max(16, limit);
        if (safe.length() <= safeLimit) {
            return safe;
        }
        String suffix = "#" + Integer.toUnsignedString(safe.hashCode(), 16);
        int headLength = Math.max(1, safeLimit - suffix.length());
        return safe.substring(0, headLength) + suffix;
    }
}
