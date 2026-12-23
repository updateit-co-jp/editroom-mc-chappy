package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reply actions for explicit prose questions. These are NOT App Server tool requests. */
final class TextQuestionSupport {
    private static final int MAX_BLOCKS = 8;
    private static final Pattern CHOICE = Pattern.compile("^(?:[-*\u2022]|[0-9]{1,2}[.)])\\s+(.+)$");
    private static final Pattern QUESTION = Pattern.compile(
            "[?\uFF1F]|(?:\u3067\u3059|\u307e\u3059|\u3088\u3044|\u3044\u3044)\u304b[\u3002\uFF1F?]"
            + "|(?:\u6559\u3048|\u9078\u629e\u3057|\u6307\u5b9a\u3057|\u56de\u7b54\u3057|\u63d0\u793a\u3057|\u5171\u6709\u3057)\u3066\u304f\u3060\u3055\u3044[\u3002\uFF1F?]?"
            + "|(?i:please\\s+(?:select|choose|specify|tell|provide|confirm))");

    private TextQuestionSupport() { }

    /** Returns null for multiple questions; callers needing each answer use parseAll(). */
    static RequestUserInputSupport.Request parse(String text) {
        List<RequestUserInputSupport.Request> requests = parseAll(text);
        return requests.size() == 1 ? requests.get(0) : null;
    }

    /**
     * Parses independent question/choice blocks, preserving their original order.
     * A malformed trailing block invalidates the entire message rather than
     * mislabelling ordinary prose as an additional question.
     */
    static List<RequestUserInputSupport.Request> parseAll(String text) {
        if (text == null || text.length() > 16_000 || text.contains("```") || text.contains("~~~")) {
            return List.of();
        }
        ArrayList<RequestUserInputSupport.Request> results = new ArrayList<>();
        StringBuilder question = new StringBuilder();
        ArrayList<RequestUserInputSupport.Option> options = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        for (String line : text.strip().split("\\R")) {
            String value = line.strip();
            if (value.isBlank()) continue;
            Matcher choice = CHOICE.matcher(value);
            if (choice.matches()) {
                String label = choice.group(1).strip();
                if (label.isBlank() || label.length() > 240 || !seen.add(label) || options.size() == 12) {
                    return List.of();
                }
                options.add(new RequestUserInputSupport.Option(label, ""));
                continue;
            }
            if (!options.isEmpty()) {
                if (!addBlock(results, question, options)) return List.of();
                question.setLength(0);
                options.clear();
                seen.clear();
            }
            if (!question.isEmpty()) question.append('\n');
            question.append(value);
            if (question.length() > 2_000 || results.size() >= MAX_BLOCKS) return List.of();
        }
        if (!addBlock(results, question, options)) return List.of();
        return List.copyOf(results);
    }

    private static boolean addBlock(List<RequestUserInputSupport.Request> results,
            StringBuilder question, List<RequestUserInputSupport.Option> options) {
        if (results.size() >= MAX_BLOCKS || question.isEmpty() || question.length() > 2_000
                || options.size() < 2 || !QUESTION.matcher(question).find()) return false;
        String id = "conversation-reply-" + (results.size() + 1);
        results.add(new RequestUserInputSupport.Request(List.of(new RequestUserInputSupport.Question(
                id, UiMessages.text("view.question.title"), question.toString(),
                true, false, List.copyOf(options))), 0L, false));
        return true;
    }

    /** Carry the original question with an answer to disambiguate several pending choices. */
    static String contextualAnswer(RequestUserInputSupport.Request request, String answer) {
        if (request == null || answer == null || answer.isBlank()) return "";
        StringBuilder result = new StringBuilder();
        for (RequestUserInputSupport.Question question : request.questions()) {
            if (!result.isEmpty()) result.append("\n\n");
            result.append(UiMessages.text("view.question.context", question.question(), answer));
        }
        return result.toString();
    }
}
