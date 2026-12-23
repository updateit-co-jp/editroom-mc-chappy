package jp.updateit.editroom.mcchappy.ui;

import java.util.List;

public final class ExecutionSettingsPolicyTestMain {
    private ExecutionSettingsPolicyTestMain() {
    }

    public static void main(String[] args) {
        ExecutionSettingsPolicy.Selection requested = ExecutionSettingsPolicy.requested("gpt-user", "high");
        ExecutionSettingsPolicy.Selection retained = ExecutionSettingsPolicy.afterThreadHandshake(
                requested, "gpt-server", "low");
        require("gpt-user".equals(retained.model()),
                "thread handshake replaced the user-selected model");
        require("high".equals(retained.reasoningEffort()),
                "thread handshake replaced the user-selected reasoning effort");

        ExecutionSettingsPolicy.Selection defaultEffort = ExecutionSettingsPolicy.afterThreadHandshake(
                ExecutionSettingsPolicy.requested("gpt-user", null), "gpt-user", "medium");
        require(defaultEffort.reasoningEffort() == null,
                "explicit model-default effort must remain Default after thread handshake");

        require("high".equals(ExecutionSettingsPolicy.chooseEffort(
                "high", false, "medium", List.of("low", "medium", "high"), false)),
                "supported effort was not retained across model refresh");
        require("medium".equals(ExecutionSettingsPolicy.chooseEffort(
                "high", false, "medium", List.of("low", "medium"), false)),
                "unsupported effort must fall back to the selected model default");
        require(ExecutionSettingsPolicy.chooseEffort(
                "high", true, "medium", List.of("low", "medium", "high"), false) == null,
                "explicit Default effort must remain Default");
        require("medium".equals(ExecutionSettingsPolicy.chooseEffort(
                "max", false, "medium", List.of("low", "medium", "high"), false)),
                "unsupported startup preference must not be injected into a model's effort list");
        require("legacy-max".equals(ExecutionSettingsPolicy.chooseEffort(
                "legacy-max", false, null, List.of(), true)),
                "historical thread effort must remain displayable when model metadata is unavailable");

        System.out.println("EXECUTION SETTINGS POLICY TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
