package jp.updateit.editroom.mcchappy.core;

import java.util.List;
import java.util.Map;

public final class ThreadForkPointsTestMain {
    private ThreadForkPointsTestMain() { }

    private static Map<String, Object> completed(String id, String prompt) {
        Map<String, Object> text = Map.of("type", "text", "text", prompt);
        Map<String, Object> user = Map.of("type", "userMessage", "content", List.of(text));
        return Map.of("id", id, "status", "completed", "items", List.of(user));
    }

    public static void main(String[] args) {
        var response = Map.<String, Object>of("data", List.of(
                Map.of("id", "running", "status", "inProgress", "items", List.of()),
                completed("completed-two", "Line one\n ".repeat(120) + "end"),
                Map.of("id", "failed", "status", "failed", "items", List.of()),
                completed("completed-one", "A simple question")));
        var points = ThreadForkPoints.fromResponse(response);
        if (points.size() != 2 || !"completed-two".equals(points.get(0).turnId())
                || !"completed-one".equals(points.get(1).turnId())
                || points.get(0).preview().contains("\n")
                || points.get(0).preview().codePointCount(0, points.get(0).preview().length()) > 100
                || !points.get(1).toString().contains("A simple question")) {
            throw new AssertionError("completed-turn selection failed: " + points);
        }
        if (!ThreadForkPoints.fromResponse(Map.of("data", List.of())).isEmpty()) {
            throw new AssertionError("empty pagination response produced phantom fork points");
        }
        System.out.println("FORK-AT POINT PARSER REGRESSION PASSED");
    }
}
