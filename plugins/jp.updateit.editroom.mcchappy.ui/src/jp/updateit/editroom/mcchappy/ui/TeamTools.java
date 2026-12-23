package jp.updateit.editroom.mcchappy.ui;

import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ServerRequest;

/**
 * Dynamic tools registered ONLY on the MULTIPLE lead agent's thread. Workers and
 * the advisor never receive this namespace, so they cannot re-delegate.
 */
final class TeamTools {
    static final String NAMESPACE = "codex_team";
    static final String SUBMIT_TASKS = "submit_tasks";
    static final String GET_TASKS = "get_tasks";
    static final String AWAIT_TASKS = "await_tasks";
    static final String SEND_TASK_MESSAGE = "send_task_message";
    static final String CANCEL_TASK = "cancel_task";
    static final String RETRY_TASK = "retry_task";
    static final String REQUEST_ADVICE = "request_advice";
    static final int MAX_TASKS_PER_CALL = 24;
    static final int MAX_AWAIT_SECONDS = 300;
    static final int DEFAULT_AWAIT_SECONDS = 120;

    private TeamTools() { }

    static boolean handles(ServerRequest request) {
        return request != null && "item/tool/call".equals(request.method())
                && NAMESPACE.equals(JsonValues.string(JsonValues.object(request.params()).get("namespace")));
    }

    /** True when a dynamic tool list (namespace entries) contains this namespace. */
    static boolean isTeamNamespace(Map<String, Object> definition) {
        return definition != null && NAMESPACE.equals(JsonValues.string(definition.get("name")));
    }

    static List<Map<String, Object>> definitions() {
        Map<String, Object> stringArray = Map.of("type", "array", "items", Map.of("type", "string"));
        Map<String, Object> task = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("title", "instructions"),
                "properties", Map.ofEntries(
                        Map.entry("key", Map.of("type", "string", "description",
                                "Optional local key so other tasks in the SAME call can list it in dependsOn.")),
                        Map.entry("title", Map.of("type", "string", "description", "Short task title (<= 80 chars).")),
                        Map.entry("instructions", Map.of("type", "string", "description",
                                "Self-contained instructions. The worker does NOT see this conversation.")),
                        Map.entry("context", Map.of("type", "string", "description",
                                "Background the worker needs: relevant files, decisions, constraints.")),
                        Map.entry("paths", Map.of("type", "array", "items", Map.of("type", "string"),
                                "description", "Files/directories this task may modify (workspace-relative, "
                                        + "e.g. MyProject/src/pkg). Required for editing tasks; overlapping "
                                        + "tasks are serialized. Empty for an editing task = runs alone.")),
                        Map.entry("readOnly", Map.of("type", "boolean", "description",
                                "True for investigation/review tasks that must not modify files.")),
                        Map.entry("dependsOn", Map.of("type", "array", "items", Map.of("type", "string"),
                                "description", "Task IDs (T1...) or keys from this call that must complete first.")),
                        Map.entry("acceptance", Map.of("type", "string", "description",
                                "Completion criteria and the verification the worker must run."))));
        Map<String, Object> emptyObject = Map.of("type", "object", "additionalProperties", false,
                "properties", Map.of());
        return List.of(Map.of(
                "type", "namespace", "name", NAMESPACE,
                "description", "Delegate independent sub-tasks to parallel worker agents and consult a read-only "
                        + "advisor. Only you (the lead) can use these tools; workers cannot delegate further.",
                "tools", List.of(
                        function(SUBMIT_TASKS, "Queue one or more worker tasks. Returns task IDs immediately; "
                                + "tasks start when their dependencies completed, their paths do not overlap a "
                                + "running task, and a worker slot is free.",
                                Map.of("type", "object", "additionalProperties", false,
                                        "required", List.of("tasks"),
                                        "properties", Map.of("tasks", Map.of("type", "array", "minItems", 1,
                                                "maxItems", MAX_TASKS_PER_CALL, "items", task)))),
                        function(GET_TASKS, "Return the status of every task, worker slots, and any undelivered "
                                + "advisor advice, without waiting.", emptyObject),
                        function(AWAIT_TASKS, "Wait until one of the given tasks (default: any active task) "
                                + "finishes, advice arrives, or the timeout expires. Returns finished results "
                                + "and advice. Call it repeatedly until no task is active.",
                                Map.of("type", "object", "additionalProperties", false, "properties", Map.of(
                                        "taskIds", stringArray,
                                        "timeoutSeconds", Map.of("type", "integer", "minimum", 1,
                                                "maximum", MAX_AWAIT_SECONDS)))),
                        function(SEND_TASK_MESSAGE, "Send an additional instruction to a running worker, or "
                                + "append it to a queued task's instructions.",
                                Map.of("type", "object", "additionalProperties", false,
                                        "required", List.of("taskId", "message"), "properties", Map.of(
                                                "taskId", Map.of("type", "string"),
                                                "message", Map.of("type", "string")))),
                        function(CANCEL_TASK, "Cancel a queued or running task. Tasks depending on it are held.",
                                Map.of("type", "object", "additionalProperties", false,
                                        "required", List.of("taskId"), "properties", Map.of(
                                                "taskId", Map.of("type", "string"),
                                                "reason", Map.of("type", "string")))),
                        function(RETRY_TASK, "Explicitly re-run a failed, cancelled or conflicted task in a new "
                                + "worker, optionally with revised instructions.",
                                Map.of("type", "object", "additionalProperties", false,
                                        "required", List.of("taskId"), "properties", Map.of(
                                                "taskId", Map.of("type", "string"),
                                                "instructions", Map.of("type", "string")))),
                        function(REQUEST_ADVICE, "Ask the read-only advisor to review the task split (kind=plan), "
                                + "progress, or the final result (kind=final). Waits up to ~4 minutes; otherwise "
                                + "the advice is delivered later by await_tasks/get_tasks.",
                                Map.of("type", "object", "additionalProperties", false,
                                        "required", List.of("kind"), "properties", Map.of(
                                                "kind", Map.of("type", "string",
                                                        "enum", List.of("plan", "progress", "final")),
                                                "note", Map.of("type", "string", "description",
                                                        "What to review: the proposed split, a concern, or "
                                                                + "the summary of the integrated result.")))))));
    }

    private static Map<String, Object> function(String name, String description, Map<String, Object> schema) {
        return Map.of("type", "function", "name", name, "deferLoading", false,
                "description", description, "inputSchema", schema);
    }

    static Map<String, Object> success(String text) {
        return Map.of("success", true, "contentItems", List.of(Map.of("type", "inputText", "text", text)));
    }

    static Map<String, Object> failure(String text) {
        return Map.of("success", false, "contentItems", List.of(Map.of("type", "inputText", "text", text)));
    }
}
