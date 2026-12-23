package jp.updateit.editroom.mcchappy.ui;

public final class PlanHandoffTestMain {
    private PlanHandoffTestMain() {
    }

    public static void main(String[] args) {
        require("one\ntwo".equals(PlanHandoff.normalizePlan(
                "prefix\n<proposed_plan>\none\ntwo\n</proposed_plan>\nsuffix")),
                "tagged plan was not extracted");
        require("plain plan".equals(PlanHandoff.normalizePlan("  plain plan  ")),
                "plain plan was not normalized");
        require(PlanHandoff.normalizePlan("  ") == null, "blank plan should be rejected");
        String handoff = PlanHandoff.newContextInstruction("step 1\nstep 2");
        require(handoff.contains("<approved_plan>\nstep 1\nstep 2\n</approved_plan>"),
                "new-context handoff did not preserve the plan");
        require(PlanHandoff.sameContextInstruction().contains("approved plan above"),
                "same-context handoff is missing the context reference");
        require(PlanHandoff.sameContextInstruction().contains("Agent/Default mode")
                        && PlanHandoff.sameContextInstruction().contains("do not return another plan"),
                "same-context handoff does not force implementation mode");
        require(handoff.contains("Agent/Default mode") && handoff.contains("planning phase is complete"),
                "new-context handoff does not force implementation mode");
        String resumed = PlanHandoff.resumedPlanInstruction("legacy step", "implement this now");
        require(resumed.contains("<resumed_plan_context>\nlegacy step\n</resumed_plan_context>"),
                "resumed Plan context was not preserved");
        require(resumed.contains("<current_user_request>\nimplement this now\n</current_user_request>"),
                "current request was not preserved in resumed Plan handoff");
        require(resumed.contains("Agent/Default mode") && resumed.contains("not as a request to create another Plan"),
                "resumed Plan handoff does not force implementation mode");
        require("gpt-last".equals(PreferenceConstants.preferredStartupModel(
                PreferenceConstants.MODEL_SELECTION_MODE_LAST_USED, "gpt-last", "gpt-fixed")),
                "last-used model mode did not prefer the remembered model");
        require("gpt-fixed".equals(PreferenceConstants.preferredStartupModel(
                PreferenceConstants.MODEL_SELECTION_MODE_LAST_USED, "", "gpt-fixed")),
                "last-used model mode did not fall back to the configured model");
        require("gpt-fixed".equals(PreferenceConstants.preferredStartupModel(
                PreferenceConstants.MODEL_SELECTION_MODE_FIXED, "gpt-last", "gpt-fixed")),
                "fixed model mode did not prefer the configured model");
        require("high".equals(PreferenceConstants.preferredStartupEffort(
                PreferenceConstants.EFFORT_SELECTION_MODE_LAST_USED, "high", "medium")),
                "last-used effort mode did not prefer the remembered effort");
        require("medium".equals(PreferenceConstants.preferredStartupEffort(
                PreferenceConstants.EFFORT_SELECTION_MODE_LAST_USED, "", "medium")),
                "last-used effort mode did not fall back to the configured effort");
        require("low".equals(PreferenceConstants.preferredStartupEffort(
                PreferenceConstants.EFFORT_SELECTION_MODE_FIXED, "high", "low")),
                "fixed effort mode did not prefer the configured effort");
        require(PreferenceConstants.isRememberedModelDefaultEffort(
                PreferenceConstants.storedLastUsedEffort(null)),
                "model-default effort selection was not preserved as a remembered state");
        require(!PreferenceConstants.usesCodexCliPlanCompletion(""),
                "blank Plan completion preference must default to doing nothing");
        require(PreferenceConstants.usesCodexCliPlanCompletion(
                PreferenceConstants.PLAN_COMPLETION_BEHAVIOR_CODEX_CLI),
                "Codex CLI Plan completion preference was not recognized");
        System.out.println("PLAN HANDOFF TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
