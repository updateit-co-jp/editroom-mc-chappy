package jp.updateit.editroom.mcchappy.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

public final class ThreadTranscriptFormatter {
    public enum Role {
        USER,
        ASSISTANT,
        PLAN,
        REASONING,
        COMMAND,
        FILES,
        SYSTEM
    }

    public record Message(Role role, String text, FileChangeRecord fileChange) {
        public Message(Role role, String text) { this(role, text, null); }

        public Message {
            role = role == null ? Role.SYSTEM : role;
            text = text == null ? "" : text;
        }
    }

    public record TurnTranscript(String id, List<Message> userMessages,
            List<Message> activityMessages, List<Message> responseMessages,
            List<Message> conversationMessages) {
        public TurnTranscript {
            userMessages = userMessages == null ? List.of() : List.copyOf(userMessages);
            activityMessages = activityMessages == null ? List.of() : List.copyOf(activityMessages);
            responseMessages = responseMessages == null ? List.of() : List.copyOf(responseMessages);
            conversationMessages = conversationMessages == null ? List.of() : List.copyOf(conversationMessages);
        }

        public TurnTranscript(String id, List<Message> users, List<Message> activity, List<Message> responses) {
            this(id, users, activity, responses, joinConversation(users, responses));
        }

        private static List<Message> joinConversation(List<Message> users, List<Message> responses) {
            ArrayList<Message> messages = new ArrayList<>();
            if (users != null) messages.addAll(users);
            if (responses != null) messages.addAll(responses);
            return messages;
        }
    }

    private ThreadTranscriptFormatter() {
    }

    public static List<TurnTranscript> turns(ThreadSnapshot thread) {
        if (thread == null || thread.turns() == null || thread.turns().isEmpty()) {
            return List.of();
        }
        ArrayList<TurnTranscript> turns = new ArrayList<>();
        for (Map<String, Object> turn : thread.turns()) {
            ArrayList<Message> users = new ArrayList<>();
            ArrayList<Message> activity = new ArrayList<>();
            ArrayList<Message> responses = new ArrayList<>();
            ArrayList<Message> conversation = new ArrayList<>();
            for (Object rawItem : JsonValues.array(turn.get("items"))) {
                int userCount = users.size();
                int responseCount = responses.size();
                Map<String, Object> item = JsonValues.object(rawItem);
                classifyItem(users, activity, responses, item);
                conversation.addAll(users.subList(userCount, users.size()));
                conversation.addAll(responses.subList(responseCount, responses.size()));
            }
            FileChangeRecord files = TurnFileChanges.fromTurn(turn);
            if (!files.files().isEmpty()) conversation.add(new Message(Role.FILES, files.summary(), files));
            turns.add(new TurnTranscript(
                    JsonValues.string(turn.get("id")), users, activity, responses, conversation));
        }
        return List.copyOf(turns);
    }

    public static List<Message> messages(ThreadSnapshot thread) {
        if (thread == null || thread.turns() == null || thread.turns().isEmpty()) {
            return List.of();
        }
        ArrayList<Message> messages = new ArrayList<>();
        for (Map<String, Object> turn : thread.turns()) {
            for (Object rawItem : JsonValues.array(turn.get("items"))) {
                appendItem(messages, JsonValues.object(rawItem));
            }
        }
        return List.copyOf(messages);
    }

    /** Returns the earliest nonblank user text, without formatting the rest of the transcript. */
    public static String firstUserText(ThreadSnapshot thread) {
        if (thread == null || thread.turns() == null) return null;
        for (Map<String, Object> turn : thread.turns()) {
            for (Object rawItem : JsonValues.array(turn.get("items"))) {
                Map<String, Object> item = JsonValues.object(rawItem);
                if (!"userMessage".equals(JsonValues.string(item.get("type")))) continue;
                String text = userMessage(item);
                if (text != null && !text.isBlank()) return text.strip();
            }
        }
        return null;
    }

    public static String format(ThreadSnapshot thread) {
        StringBuilder out = new StringBuilder();
        for (Message message : messages(thread)) {
            appendBlock(out, title(message.role()), message.text());
        }
        return out.toString();
    }

    public static String latestPlan(ThreadSnapshot thread) {
        String latest = null;
        for (Message message : messages(thread)) {
            if (message.role() != Role.PLAN) {
                continue;
            }
            String normalized = normalizePlan(message.text());
            if (normalized != null) {
                latest = normalized;
            }
        }
        return latest;
    }

    private static String normalizePlan(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        int start = text.indexOf("<proposed_plan>");
        if (start < 0) {
            return text.strip();
        }
        start += "<proposed_plan>".length();
        int end = text.indexOf("</proposed_plan>", start);
        return (end < 0 ? text.substring(start) : text.substring(start, end)).strip();
    }

    private static void classifyItem(List<Message> users, List<Message> activity,
            List<Message> responses, Map<String, Object> item) {
        String type = JsonValues.string(item.get("type"));
        if (type == null) {
            return;
        }
        switch (type) {
        case "userMessage" -> add(users, Role.USER, userMessage(item));
        case "agentMessage" -> {
            String text = JsonValues.string(item.get("text"));
            String phase = JsonValues.string(item.get("phase"));
            if ("commentary".equals(phase)) {
                add(activity, Role.REASONING, text);
            } else {
                add(responses, isProposedPlan(text) ? Role.PLAN : Role.ASSISTANT, text);
            }
        }
        case "plan" -> add(responses, Role.PLAN, JsonValues.string(item.get("text")));
        case "reasoning" -> add(activity, Role.REASONING, reasoning(item));
        case "commandExecution" -> add(activity, Role.COMMAND, command(item));
        case "fileChange" -> add(activity, Role.FILES, fileChange(item));
        case "mcpToolCall" -> add(activity, Role.SYSTEM, mcpToolCall(item));
        case "dynamicToolCall" -> add(activity, Role.SYSTEM, dynamicToolCall(item));
        case "webSearch" -> add(activity, Role.SYSTEM, genericItem("Web search", item));
        case "imageView" -> add(activity, Role.SYSTEM, genericItem("Image view", item));
        case "imageGeneration" -> add(activity, Role.SYSTEM, genericItem("Image generation", item));
        case "collabAgentToolCall" -> add(activity, Role.SYSTEM, genericItem("Agent tool", item));
        case "subAgentActivity" -> add(activity, Role.SYSTEM, genericItem("Sub-agent", item));
        case "sleep" -> add(activity, Role.SYSTEM, genericItem("Wait", item));
        case "contextCompaction" -> add(activity, Role.SYSTEM, "Conversation context compacted");
        default -> add(activity, Role.SYSTEM, genericItem(type, item));
        }
    }

    private static void appendItem(List<Message> messages, Map<String, Object> item) {
        String type = JsonValues.string(item.get("type"));
        if (type == null) {
            return;
        }
        switch (type) {
        case "userMessage" -> add(messages, Role.USER, userMessage(item));
        case "agentMessage" -> {
            String text = JsonValues.string(item.get("text"));
            String phase = JsonValues.string(item.get("phase"));
            add(messages, "commentary".equals(phase)
                    ? Role.REASONING
                    : (isProposedPlan(text) ? Role.PLAN : Role.ASSISTANT), text);
        }
        case "reasoning" -> add(messages, Role.REASONING, reasoning(item));
        case "commandExecution" -> add(messages, Role.COMMAND, command(item));
        case "fileChange" -> {
            FileChangeRecord files = FileChangeRecord.fromItem(item);
            if (files == null) add(messages, Role.FILES, fileChange(item));
            else messages.add(new Message(Role.FILES, files.summary(), files));
        }
        case "plan" -> add(messages, Role.PLAN, JsonValues.string(item.get("text")));
        case "mcpToolCall" -> add(messages, Role.SYSTEM, mcpToolCall(item));
        case "dynamicToolCall" -> add(messages, Role.SYSTEM, dynamicToolCall(item));
        default -> {
            // Unknown persisted items are intentionally ignored in the flat compatibility transcript.
        }
        }
    }

    private static boolean isProposedPlan(String text) {
        return text != null && text.contains("<proposed_plan>");
    }

    private static void add(List<Message> messages, Role role, String text) {
        if (text != null && !text.isBlank()) {
            messages.add(new Message(role, text.strip()));
        }
    }

    private static String userMessage(Map<String, Object> item) {
        StringBuilder text = new StringBuilder();
        for (Object raw : JsonValues.array(item.get("content"))) {
            Map<String, Object> content = JsonValues.object(raw);
            if ("text".equals(JsonValues.string(content.get("type")))) {
                String part = visibleUserText(JsonValues.string(content.get("text")));
                if (!text.isEmpty()) text.append('\n');
                text.append(part);
            }
        }
        return text.toString();
    }

    /**
     * Project a complete user text part for history, resumed turns and copy.
     * Undo the decorators in reverse order, before paging or Markdown rendering.
     * Preview/title cleanup is deliberately more permissive for truncated titles.
     */
    public static String visibleUserText(String text) {
        if (text == null || text.isEmpty()) return "";
        return visiblePrompt(text).text();
    }

    private static ProjectScope.PromptSlice visiblePrompt(String text) {
        String message = AgentsMdSupport.stripGeneratedSuffix(text);
        return ProjectScope.stripGeneratedScope(ContextModeInstructions.stripGeneratedSuffix(message));
    }

    /** Preserve all non-positional attributes of a replayed text part. */
    public static Map<String, Object> visibleUserPart(Map<String, Object> part) {
        if (!"text".equals(part.get("type")) || !(part.get("text") instanceof String input)) return part;
        var prompt = visiblePrompt(input);
        if (prompt.text().equals(input)) return part;
        var visible = new LinkedHashMap<>(part);
        visible.put("text", prompt.text());
        for (String key : List.of("text_elements", "textElements")) {
            if (!part.containsKey(key)) continue;
            var elements = JsonValues.array(part.get(key));
            if (elements.isEmpty()) continue;
            int offset = input.substring(0, prompt.start()).getBytes(StandardCharsets.UTF_8).length;
            byte[] bytes = prompt.text().getBytes(StandardCharsets.UTF_8);
            var kept = new ArrayList<Object>();
            for (Object raw : elements) {
                var element = JsonValues.object(raw);
                String rangeKey = element.containsKey("byteRange") ? "byteRange" : "byte_range";
                var range = JsonValues.object(element.get(rangeKey));
                long start = JsonValues.longValueOrDefault(range.get("start"), -1);
                long end = JsonValues.longValueOrDefault(range.get("end"), -1);
                // Codex offsets refer to [start, end) of this UTF-8 part.
                // Never clip a placeholder into a different word or code point.
                if (start < offset || end < start || end - offset > bytes.length
                        || !boundary(bytes, (int) (start - offset)) || !boundary(bytes, (int) (end - offset))) continue;
                var shifted = new LinkedHashMap<>(range);
                shifted.put("start", start - offset);
                shifted.put("end", end - offset);
                var copy = new LinkedHashMap<>(element);
                copy.put(rangeKey, shifted);
                kept.add(copy);
            }
            visible.put(key, kept);
        }
        return visible;
    }

    private static boolean boundary(byte[] bytes, int index) {
        return index == bytes.length || (bytes[index] & 0xc0) != 0x80;
    }

    private static String reasoning(Map<String, Object> item) {
        StringBuilder text = new StringBuilder();
        for (Object value : JsonValues.array(item.get("summary"))) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            if (value instanceof String string) {
                text.append(string);
            } else {
                Map<String, Object> map = JsonValues.object(value);
                String part = JsonValues.string(map.get("text"));
                if (part != null) {
                    text.append(part);
                }
            }
        }
        return text.toString();
    }

    private static String command(Map<String, Object> item) {
        String command = JsonValues.string(item.get("command"));
        String output = JsonValues.string(item.get("aggregatedOutput"));
        String status = JsonValues.string(item.get("status"));
        StringBuilder text = new StringBuilder();
        if (command != null) {
            text.append("$ ").append(command);
        }
        if (status != null) {
            text.append("\nStatus: ").append(status);
        }
        if (output != null && !output.isBlank()) {
            text.append('\n').append(output);
        }
        return text.toString();
    }

    private static String fileChange(Map<String, Object> item) {
        StringBuilder text = new StringBuilder();
        for (Object raw : JsonValues.array(item.get("changes"))) {
            Map<String, Object> change = JsonValues.object(raw);
            if (!text.isEmpty()) {
                text.append('\n');
            }
            String kind = FileChangeRecord.kind(change.get("kind"));
            String path = JsonValues.string(change.get("path"));
            text.append(kind == null ? "change" : kind).append(' ')
                    .append(path == null ? "" : path);
        }
        String status = JsonValues.string(item.get("status"));
        if (status != null) {
            text.append("\nStatus: ").append(status);
        }
        return text.toString();
    }

    private static String mcpToolCall(Map<String, Object> item) {
        String server = JsonValues.string(item.get("server"));
        String tool = JsonValues.string(item.get("tool"));
        String status = JsonValues.string(item.get("status"));
        StringBuilder text = new StringBuilder("MCP");
        if (server != null && !server.isBlank()) {
            text.append(' ').append(server);
        }
        if (tool != null && !tool.isBlank()) {
            text.append('/').append(tool);
        }
        if (status != null && !status.isBlank()) {
            text.append("\nStatus: ").append(status);
        }
        Object error = item.get("error");
        if (error != null) {
            text.append("\nError: ").append(error);
        }
        Object result = item.get("result");
        if (result != null) {
            text.append("\nResult: ").append(result);
        }
        return text.toString();
    }

    private static String dynamicToolCall(Map<String, Object> item) {
        String namespace = JsonValues.string(item.get("namespace"));
        String tool = JsonValues.string(item.get("tool"));
        String status = JsonValues.string(item.get("status"));
        StringBuilder text = new StringBuilder("Tool");
        if (namespace != null && !namespace.isBlank()) {
            text.append(' ').append(namespace);
        }
        if (tool != null && !tool.isBlank()) {
            text.append('/').append(tool);
        }
        if (status != null && !status.isBlank()) {
            text.append("\nStatus: ").append(status);
        }
        Object content = item.get("contentItems");
        if (content != null) {
            text.append("\nOutput: ").append(content);
        }
        return text.toString();
    }

    private static String genericItem(String label, Map<String, Object> item) {
        String safeLabel = label == null || label.isBlank() ? "Activity" : label;
        LinkedHashMap<String, Object> details = new LinkedHashMap<>(item);
        details.remove("id");
        details.remove("type");
        return details.isEmpty() ? safeLabel : safeLabel + "\n" + details;
    }

    private static String title(Role role) {
        return switch (role) {
        case USER -> "You";
        case ASSISTANT -> "Codex";
        case PLAN -> "Plan";
        case REASONING -> "Reasoning summary";
        case COMMAND -> "Command";
        case FILES -> "Files";
        case SYSTEM -> "System";
        };
    }

    private static void appendBlock(StringBuilder out, String title, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (!out.isEmpty()) {
            out.append('\n');
        }
        out.append(title).append(":\n").append(text.strip()).append('\n');
    }
}
