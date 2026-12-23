package jp.updateit.editroom.mcchappy.ui;

/** Converts a finalized Plan-mode response into an implementation handoff. */
final class PlanHandoff {
    private static final String OPEN_TAG = "<proposed_plan>";
    private static final String CLOSE_TAG = "</proposed_plan>";

    private PlanHandoff() {
    }

    static String normalizePlan(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        int start = trimmed.indexOf(OPEN_TAG);
        if (start >= 0) {
            int contentStart = start + OPEN_TAG.length();
            int end = trimmed.indexOf(CLOSE_TAG, contentStart);
            if (end >= contentStart) {
                String plan = trimmed.substring(contentStart, end).trim();
                return plan.isEmpty() ? null : plan;
            }
        }
        return trimmed;
    }

    static String sameContextInstruction() {
        return "Implement the approved plan above now in Agent/Default mode. The planning phase is complete. "
                + "Perform the required edits, commands, and verification now; do not return another plan unless "
                + "a blocking ambiguity requires user input.";
    }

    static String newContextInstruction(String plan) {
        String normalized = normalizePlan(plan);
        if (normalized == null) {
            throw new IllegalArgumentException("plan must not be blank");
        }
        return "Implement the following approved plan in this new context in Agent/Default mode. The planning "
                + "phase is complete. Treat this as the authoritative plan, perform the required edits, commands, "
                + "tools, and verification now, and do not return to planning unless a blocking ambiguity is "
                + "discovered.\n\n<approved_plan>\n"
                + normalized
                + "\n</approved_plan>";
    }

    static String resumedPlanInstruction(String plan, String currentRequest) {
        String normalized = normalizePlan(plan);
        if (normalized == null) {
            return currentRequest;
        }
        String request = currentRequest == null ? "" : currentRequest.strip();
        return "The following Plan was recovered from the resumed thread's persisted history. "
                + "Treat it as prior conversation context, not as a request to create another Plan. "
                + "Use it when relevant to the current user request and proceed in Agent/Default mode with "
                + "edits, commands, tools, and verification.\n\n<resumed_plan_context>\n"
                + normalized
                + "\n</resumed_plan_context>\n\n<current_user_request>\n"
                + request
                + "\n</current_user_request>";
    }
}
