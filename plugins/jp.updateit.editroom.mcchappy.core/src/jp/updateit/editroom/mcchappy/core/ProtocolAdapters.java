package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelInfo;

public final class ProtocolAdapters {
    private ProtocolAdapters() {
    }

    public static String modelLabel(ModelInfo model) {
        String name = model.displayName();
        if (name == null || name.isBlank() || name.equals(model.id())) {
            return model.id();
        }
        return name + " (" + model.id() + ")";
    }

    public static List<String> reasoningEfforts(ModelInfo model) {
        ArrayList<String> values = new ArrayList<>();
        for (Object value : model.supportedReasoningEfforts()) {
            String effort = effortValue(value);
            if (effort != null && !effort.isBlank() && !values.contains(effort)) {
                values.add(effort);
            }
        }
        if (values.isEmpty()) {
            Object raw = model.raw().get("supportedReasoningEfforts");
            for (Object value : JsonValues.array(raw)) {
                String effort = effortValue(value);
                if (effort != null && !effort.isBlank() && !values.contains(effort)) {
                    values.add(effort);
                }
            }
        }
        if (values.isEmpty() && model.defaultReasoningEffort() != null) {
            values.add(model.defaultReasoningEffort());
        }
        return List.copyOf(values);
    }

    private static String effortValue(Object value) {
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Map<?, ?> raw) {
            Map<String, Object> map = JsonValues.object(raw);
            for (String key : List.of("reasoningEffort", "effort", "value", "id")) {
                String result = JsonValues.string(map.get(key));
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }
}
