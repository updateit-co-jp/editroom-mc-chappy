package jp.updateit.editroom.mcchappy.ui;

import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.JsonValues;

public final class RequestUserInputSupportTestMain {
    private RequestUserInputSupportTestMain() {
    }

    public static void main(String[] args) {
        require(RequestUserInputSupport.handles("item/tool/requestUserInput"),
                "current request_user_input method is not recognized");
        require(RequestUserInputSupport.handles("tool/requestUserInput"),
                "legacy request_user_input method is not recognized");
        require(!RequestUserInputSupport.handles("item/commandExecution/requestApproval"),
                "approval request must not be treated as request_user_input");

        Map<String, Object> payload = Map.of(
                "threadId", "thread-1",
                "turnId", "turn-1",
                "itemId", "item-1",
                "questions", List.of(Map.of(
                        "id", "db_strategy",
                        "header", "DB strategy",
                        "question", "Which database strategy should be used?",
                        "isOther", true,
                        "isSecret", false,
                        "options", List.of(
                                Map.of("label", "PostgreSQL first", "description", "Optimize for PostgreSQL"),
                                Map.of("label", "PostgreSQL/Oracle compatible",
                                        "description", "Keep the shared JPA implementation")))),
                "autoResolutionMs", 15_000L);

        RequestUserInputSupport.Request request = RequestUserInputSupport.parse(payload);
        require(request.questions().size() == 1, "question count mismatch");
        RequestUserInputSupport.Question question = request.questions().get(0);
        require("db_strategy".equals(question.id()), "question id mismatch");
        require("DB strategy".equals(question.header()), "question header mismatch");
        require(question.otherAllowed(), "Other option was not preserved");
        require(!question.secret(), "question secret flag mismatch");
        require(question.options().size() == 2, "question options were not parsed");
        require(request.autoResolutionMillis() == 15_000L, "auto resolution timeout mismatch");

        Map<String, Object> response = RequestUserInputSupport.response(Map.of(
                question.id(), List.of(question.options().get(1).label())));
        Map<String, Object> answers = JsonValues.object(response.get("answers"));
        Map<String, Object> answer = JsonValues.object(answers.get("db_strategy"));
        require(List.of("PostgreSQL/Oracle compatible").equals(JsonValues.array(answer.get("answers"))),
                "selected option was not serialized using the request_user_input response schema: " + response);

        require("user_note: shared SQL only".equals(RequestUserInputSupport.freeFormAnswer(" shared SQL only ")),
                "free-form answer encoding mismatch");
        require(RequestUserInputSupport.freeFormAnswer("x".repeat(100_000)).length() <= 8_011,
                "free-form request input must not retain an unbounded pasted value");
        require(JsonValues.object(RequestUserInputSupport.emptyResponse().get("answers")).isEmpty(),
                "empty response must contain an empty answers object");

        require(RequestUserInputSupport.shouldAutoAdvanceOption("PostgreSQL first"),
                "A normal radio selection must advance to the next question");
        require(!RequestUserInputSupport.shouldAutoAdvanceOption("None of the above"),
                "NONE-style choices must stay on the current step");
        require(!RequestUserInputSupport.shouldAutoAdvanceOption("Other"),
                "Other must stay on the current step for free-form input");
        require(!RequestUserInputSupport.shouldAutoAdvanceOption("その他"),
                "Japanese Other must stay on the current step for free-form input");


        List<Map<String, Object>> manyQuestions = java.util.stream.IntStream.range(0, 20)
                .mapToObj(index -> Map.<String, Object>of(
                        "id", "id-" + index,
                        "header", "h".repeat(500),
                        "question", "q".repeat(5_000),
                        "options", java.util.stream.IntStream.range(0, 30)
                                .mapToObj(option -> Map.<String, Object>of(
                                        "label", "l".repeat(500),
                                        "description", "d".repeat(2_000)))
                                .toList()))
                .toList();
        RequestUserInputSupport.Request bounded = RequestUserInputSupport.parse(
                Map.of("questions", manyQuestions));
        require(bounded.questions().size() == 8,
                "request_user_input must cap the number of rendered question groups");
        require(bounded.questions().get(0).options().size() == 12,
                "request_user_input must cap the number of rendered options");
        require(bounded.questions().get(0).question().length() <= 2_000,
                "request_user_input question text must stay bounded");

        require(request.blocking(), "Missing isBlocking must preserve legacy blocking semantics");
        var nonBlocking = new java.util.LinkedHashMap<String, Object>(payload);
        nonBlocking.put("isBlocking", false);
        require(!RequestUserInputSupport.parse(nonBlocking).blocking(),
                "Explicit isBlocking=false must take precedence over obsolete timeout");
        require("PostgreSQL/Oracle compatible".equals(RequestUserInputSupport.displayAnswers(request, response)),
                "The transcript must show the exact answered choice");
        var secret = new RequestUserInputSupport.Request(List.of(new RequestUserInputSupport.Question(
                "secret", "Token", "Token?", false, true, List.of())), 0L);
        String display = RequestUserInputSupport.displayAnswers(secret,
                RequestUserInputSupport.response(Map.of("secret", List.of("sensitive-token"))));
        require("[redacted]".equals(display) && !display.contains("sensitive"),
                "Secrets must never be added to the transcript or replay journal");
        System.out.println("REQUEST USER INPUT SUPPORT TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
