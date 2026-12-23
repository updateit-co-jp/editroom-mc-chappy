package jp.updateit.editroom.mcchappy.core;

import java.util.Map;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Runtime settings returned by thread/start or thread/resume together with the thread snapshot. */
public record ThreadSession(
        ThreadSnapshot thread,
        String model,
        String modelProvider,
        String reasoningEffort) {

    public ThreadSession {
        thread = thread == null ? ThreadSnapshot.empty() : thread;
        model = normalize(model);
        modelProvider = normalize(modelProvider);
        reasoningEffort = normalize(reasoningEffort);
    }

    public static ThreadSession fromMap(Map<String, Object> result) {
        Map<String, Object> safe = result == null ? Map.of() : result;
        ThreadSnapshot snapshot = ThreadSnapshot.fromMap(JsonValues.object(safe.get("thread")));
        Map<String, Object> thread = snapshot.raw();
        return new ThreadSession(
                snapshot,
                firstString(safe, thread, "model", "modelId", "model_id"),
                firstString(safe, thread, "modelProvider", "model_provider"),
                firstString(safe, thread, "reasoningEffort", "reasoning_effort"));
    }

    public ThreadSession withThread(ThreadSnapshot snapshot) {
        ThreadSnapshot safe = snapshot == null ? ThreadSnapshot.empty() : snapshot;
        Map<String, Object> thread = safe.raw();
        return new ThreadSession(
                safe,
                firstNonBlank(model, firstString(Map.of(), thread, "model", "modelId", "model_id")),
                firstNonBlank(modelProvider, firstString(Map.of(), thread, "modelProvider", "model_provider")),
                firstNonBlank(reasoningEffort,
                        firstString(Map.of(), thread, "reasoningEffort", "reasoning_effort")));
    }

    private static String firstString(
            Map<String, Object> primary, Map<String, Object> fallback, String... keys) {
        String value = JsonValues.string(JsonValues.first(primary, keys));
        if (value == null || value.isBlank()) {
            value = JsonValues.string(JsonValues.first(fallback, keys));
        }
        return value;
    }

    private static String firstNonBlank(String primary, String fallback) {
        return primary == null || primary.isBlank() ? fallback : primary;
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
