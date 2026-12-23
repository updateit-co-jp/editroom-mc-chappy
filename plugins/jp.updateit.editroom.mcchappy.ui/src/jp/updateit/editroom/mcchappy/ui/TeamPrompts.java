package jp.updateit.editroom.mcchappy.ui;

import java.util.List;

/** Role instructions for MULTIPLE mode. Plain text; no SWT. */
final class TeamPrompts {
    static final int MAX_RESULT_CHARS = 12_000;

    private TeamPrompts() { }

    /** Prepended to the user's request for the lead agent. */
    static String leadInstruction(String userMessage, MultipleAgentSettings settings,
            MultipleAgentSettings.Resolved worker, MultipleAgentSettings.Resolved advisor,
            String previousContext) {
        StringBuilder text = new StringBuilder();
        text.append("<codex-eclipse-multiple-mode>\n")
                .append("You are the LEAD agent of a small team running inside Eclipse. You own task splitting, ")
                .append("delegation, re-assignment, integration and the final answer.\n")
                .append("Team: up to ").append(settings.maxWorkers())
                .append(" worker agents run in parallel (plug-in-wide limit; model ").append(worker.describe())
                .append(") and one read-only advisor (model ").append(advisor.describe()).append(").\n")
                .append("Use the codex_team tools:\n")
                .append("1. Inspect the request and the code enough to split it into independent tasks with ")
                .append("dependencies, the paths each editing task may modify, and acceptance criteria.\n")
                .append("2. Call request_advice(kind=plan) with the proposed split, adjust it, then submit_tasks.\n")
                .append("3. Call await_tasks repeatedly. React to results and advisor advice: send_task_message, ")
                .append("cancel_task, retry_task, or submit follow-up tasks.\n")
                .append("4. After every task has finished, integrate: resolve shared files, run project-wide ")
                .append("formatting/builds/tests yourself (never delegate these), and verify the whole result.\n")
                .append("5. Call request_advice(kind=final) with a summary, address the advice, then answer with ")
                .append("the outcome, verification results and unresolved issues.\n")
                .append("Rules: do not delegate work that cannot be split - do it yourself serially; never create ")
                .append("tasks only to fill slots. Give each task self-contained instructions (workers do not see ")
                .append("this conversation). Declare non-overlapping paths for editing tasks; shared configuration ")
                .append("and project-wide changes stay with you. Do not end your turn while any task is still ")
                .append("queued or running - the team is not complete until all tasks and conflicts are handled.\n")
                .append("</codex-eclipse-multiple-mode>\n\n");
        if (previousContext != null && !previousContext.isBlank()) {
            text.append("<previous-conversation-context>\n").append(bounded(previousContext, 8_000))
                    .append("\n</previous-conversation-context>\n\n");
        }
        return text.append(userMessage).toString();
    }

    static String workerInstruction(String goal, String taskId, String title, String instructions,
            String context, List<String> paths, boolean readOnly, String acceptance, String otherTasks) {
        StringBuilder text = new StringBuilder();
        text.append("You are a WORKER agent (task ").append(taskId).append(") in a team led by another agent ")
                .append("inside Eclipse. Complete ONLY your task. You cannot delegate to other agents.\n\n")
                .append("Overall goal of the team (for context only):\n").append(bounded(goal, 4_000)).append("\n\n")
                .append("Your task: ").append(title).append("\n").append(instructions).append("\n");
        if (context != null && !context.isBlank()) {
            text.append("\nBackground:\n").append(context).append("\n");
        }
        if (readOnly) {
            text.append("\nThis is a READ-ONLY task: do not modify any file.\n");
        } else if (paths == null || paths.isEmpty()) {
            text.append("\nNo explicit path scope was declared; keep changes minimal and strictly within the task.\n");
        } else {
            text.append("\nYou may modify ONLY these paths:\n");
            for (String path : paths) text.append("- ").append(path).append('\n');
            text.append("Modifying anything else stops your task and is reported to the lead. If you need ")
                    .append("a change elsewhere, describe it in your final answer instead.\n");
        }
        if (otherTasks != null && !otherTasks.isBlank()) {
            text.append("\nOther workers run concurrently in the same workspace; do not touch their areas:\n")
                    .append(otherTasks).append('\n');
        }
        text.append("\nDo not run project-wide formatting, clean builds or other workspace-wide operations; ")
                .append("the lead runs them after integration.\n");
        if (acceptance != null && !acceptance.isBlank()) {
            text.append("\nAcceptance criteria:\n").append(acceptance).append('\n');
        }
        text.append("\nEnd with a final answer containing exactly these sections: Changes (files and what ")
                .append("changed), Verification (commands/checks run and results), Concerns (risks, open ")
                .append("questions, changes needed outside your scope).");
        return text.toString();
    }

    static String advisorInstruction(String goal, List<String> reviewKinds, String notes, String teamSnapshot,
            boolean firstReview) {
        StringBuilder text = new StringBuilder();
        if (firstReview) {
            text.append("You are the ADVISOR of an agent team working inside Eclipse. You are read-only: never ")
                    .append("modify files, never run commands that change state, and you cannot control workers. ")
                    .append("The lead agent decides; you review and advise. Be concise and concrete: list only ")
                    .append("actionable risks, missing work, overlaps between tasks, and verification gaps. ")
                    .append("If everything looks fine, say so in one line.\n\n")
                    .append("Overall goal:\n").append(bounded(goal, 6_000)).append("\n\n");
        }
        text.append("Review requested: ").append(String.join(", ", reviewKinds)).append('\n');
        if (notes != null && !notes.isBlank()) {
            text.append("Notes from the lead:\n").append(bounded(notes, 8_000)).append('\n');
        }
        text.append("\nCurrent team state:\n").append(teamSnapshot);
        return text.toString();
    }

    static String bounded(String value, int max) {
        if (value == null) return "";
        if (value.length() <= max) return value;
        return value.substring(0, max) + "\n...[truncated " + (value.length() - max) + " chars]";
    }
}
