package jp.updateit.editroom.mcchappy.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class MiniJsonAdversarialTestMain {
    private MiniJsonAdversarialTestMain() {
    }

    public static void main(String[] args) {
        Object valid = MiniJson.parse("{\"items\":[1,2,{\"ok\":true}]}");
        require(valid instanceof Map<?, ?>, "ordinary JSON must still parse");

        StringBuilder deep = new StringBuilder();
        for (int index = 0; index < 140; index++) {
            deep.append('[');
        }
        deep.append('0');
        for (int index = 0; index < 140; index++) {
            deep.append(']');
        }
        expectFailure(() -> MiniJson.parse(deep.toString()), "deep JSON input must be rejected");

        StringBuilder wide = new StringBuilder("[");
        for (int index = 0; index < 50_001; index++) {
            if (index > 0) {
                wide.append(',');
            }
            wide.append('0');
        }
        wide.append(']');
        expectFailure(() -> MiniJson.parse(wide.toString()),
                "oversized JSON collections must be rejected");

        ArrayList<Object> excessiveOutput = new ArrayList<>();
        for (int index = 0; index < 50_001; index++) {
            excessiveOutput.add(index);
        }
        expectFailure(() -> MiniJson.stringify(excessiveOutput),
                "oversized JSON output collections must be rejected");

        List<Object> cyclic = new ArrayList<>();
        cyclic.add(cyclic);
        expectFailure(() -> MiniJson.stringify(cyclic), "cyclic JSON output must be rejected");

        Object nested = List.of(List.of(List.of("safe")));
        require("[[[\"safe\"]]]".equals(MiniJson.stringify(nested)),
                "ordinary nested JSON must still serialize");
        System.out.println("MINI JSON ADVERSARIAL LIMIT TEST PASSED");
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
