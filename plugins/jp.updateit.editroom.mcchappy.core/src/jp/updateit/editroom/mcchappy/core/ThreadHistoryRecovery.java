package jp.updateit.editroom.mcchappy.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/**
 * Recovers legacy Codex rollout history when the App Server cannot project the
 * persisted turns after an upgrade or state database migration.
 */
public final class ThreadHistoryRecovery {
    private static final int MAX_MESSAGES = 400;
    private static final int MAX_TEXT_CHARS = 2_000_000;
    private static final int MAX_SEARCH_DEPTH = 5;

    private ThreadHistoryRecovery() {
    }

    public static ThreadSnapshot recoverMissingHistory(ThreadSnapshot snapshot, String threadId) {
        return recoverMissingHistory(snapshot, threadId, defaultCodexHome());
    }

    static ThreadSnapshot recoverMissingHistory(ThreadSnapshot snapshot, String threadId, Path codexHome) {
        ThreadSnapshot safe = snapshot == null ? ThreadSnapshot.empty() : snapshot;
        if (threadId == null || threadId.isBlank() || codexHome == null) {
            return safe;
        }
        boolean missingAllTurns = safe.turns().isEmpty();
        boolean missingPlan = !containsProposedPlan(safe.turns());
        if (!missingAllTurns && !missingPlan) {
            return safe;
        }
        Optional<Path> rollout = findRollout(codexHome, threadId);
        if (rollout.isEmpty()) {
            return missingAllTurns ? markIncomplete(safe, "rollout-not-found") : safe;
        }
        try {
            RecoveredHistory recovered = readRollout(rollout.get());
            if (recovered.turns().isEmpty()) {
                return missingAllTurns ? markIncomplete(safe, "rollout-contained-no-visible-turns") : safe;
            }
            boolean recoveredPlanAvailable = containsProposedPlan(recovered.turns());
            List<Map<String, Object>> restoredTurns = missingAllTurns
                    ? recovered.turns()
                    : appendRecoveredPlan(safe.turns(), recovered.turns());
            boolean planAdded = missingPlan && recoveredPlanAvailable;
            if (!missingAllTurns && !planAdded) {
                return safe;
            }
            LinkedHashMap<String, Object> raw = new LinkedHashMap<>(safe.raw());
            raw.put("historyRecoverySource", rollout.get().toAbsolutePath().normalize().toString());
            raw.put("historyRecovered", true);
            if (planAdded) {
                raw.put("historyPlanRecovered", true);
            }
            if (recovered.model() != null && JsonValues.string(raw.get("model")) == null) {
                raw.put("model", recovered.model());
            }
            if (recovered.reasoningEffort() != null
                    && JsonValues.string(raw.get("reasoningEffort")) == null) {
                raw.put("reasoningEffort", recovered.reasoningEffort());
            }
            String modelProvider = firstNonBlank(safe.modelProvider(), recovered.modelProvider());
            String cwd = firstNonBlank(safe.cwd(), recovered.cwd());
            return new ThreadSnapshot(
                    firstNonBlank(safe.id(), threadId),
                    safe.preview(),
                    safe.name(),
                    modelProvider,
                    cwd,
                    restoredTurns,
                    JsonValues.immutableObject(raw));
        } catch (IOException | RuntimeException error) {
            return missingAllTurns
                    ? markIncomplete(safe, "rollout-read-failed:" + error.getClass().getSimpleName())
                    : safe;
        }
    }


    private static List<Map<String, Object>> appendRecoveredPlan(
            List<Map<String, Object>> existingTurns, List<Map<String, Object>> recoveredTurns) {
        String plan = latestProposedPlan(recoveredTurns);
        if (plan == null) {
            return existingTurns;
        }
        ArrayList<Map<String, Object>> merged = new ArrayList<>(existingTurns);
        merged.add(turn("legacy-recovered-plan", List.of(Map.of(
                "type", "agentMessage",
                "phase", "final_answer",
                "text", plan))));
        return List.copyOf(merged);
    }

    private static boolean containsProposedPlan(List<Map<String, Object>> turns) {
        return latestProposedPlan(turns) != null;
    }

    private static String latestProposedPlan(List<Map<String, Object>> turns) {
        String latest = null;
        for (Map<String, Object> turn : turns == null ? List.<Map<String, Object>>of() : turns) {
            for (Object raw : JsonValues.array(turn.get("items"))) {
                Map<String, Object> item = JsonValues.object(raw);
                String type = JsonValues.string(item.get("type"));
                String text = JsonValues.string(item.get("text"));
                if (("agentMessage".equals(type) || "plan".equals(type))
                        && text != null && text.contains("<proposed_plan>")) {
                    latest = text;
                }
            }
        }
        return latest;
    }

    private static ThreadSnapshot markIncomplete(ThreadSnapshot snapshot, String reason) {
        LinkedHashMap<String, Object> raw = new LinkedHashMap<>(snapshot.raw());
        raw.put("historyIncomplete", true);
        raw.put("historyRecoveryFailure", reason);
        return new ThreadSnapshot(snapshot.id(), snapshot.preview(), snapshot.name(), snapshot.modelProvider(),
                snapshot.cwd(), snapshot.turns(), JsonValues.immutableObject(raw));
    }

    private static Optional<Path> findRollout(Path codexHome, String threadId) {
        ArrayList<Path> matches = new ArrayList<>();
        for (String directory : List.of("sessions", "archived_sessions")) {
            Path root = codexHome.resolve(directory);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> paths = Files.find(root, MAX_SEARCH_DEPTH,
                    (path, attrs) -> isMatchingRollout(path, attrs, threadId))) {
                paths.forEach(matches::add);
            } catch (IOException ignored) {
                // Try the other history directory. Missing legacy data is handled by the caller.
            }
        }
        return matches.stream().max(Comparator.comparingLong(ThreadHistoryRecovery::lastModified));
    }

    private static boolean isMatchingRollout(Path path, BasicFileAttributes attrs, String threadId) {
        if (path == null || attrs == null || !attrs.isRegularFile()) {
            return false;
        }
        String name = path.getFileName().toString();
        return name.endsWith("-" + threadId + ".jsonl")
                || name.equals(threadId + ".jsonl")
                || (name.contains(threadId) && name.endsWith(".jsonl"));
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException error) {
            return Long.MIN_VALUE;
        }
    }

    private static RecoveredHistory readRollout(Path rollout) throws IOException {
        ArrayList<RecoveredMessage> messages = new ArrayList<>();
        Metadata metadata = new Metadata();
        int totalChars = 0;
        try (BufferedReader reader = Files.newBufferedReader(rollout, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                Map<String, Object> envelope;
                try {
                    envelope = MiniJson.parseObject(line);
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                String envelopeType = JsonValues.string(envelope.get("type"));
                Map<String, Object> payload = JsonValues.object(envelope.get("payload"));
                if ("session_meta".equals(envelopeType)) {
                    metadata.acceptSession(payload);
                    continue;
                }
                if ("turn_context".equals(envelopeType)) {
                    metadata.acceptTurnContext(payload);
                    continue;
                }
                List<RecoveredMessage> extracted = switch (envelopeType == null ? "" : envelopeType) {
                case "response_item" -> responseItem(payload);
                case "event_msg" -> eventMessage(payload);
                case "compacted" -> compacted(payload);
                default -> List.of();
                };
                for (RecoveredMessage message : extracted) {
                    if (message.text().isBlank() || isDuplicate(messages, message)) {
                        continue;
                    }
                    messages.add(message);
                    totalChars += message.text().length();
                    while (messages.size() > MAX_MESSAGES || totalChars > MAX_TEXT_CHARS) {
                        RecoveredMessage removed = messages.remove(0);
                        totalChars -= removed.text().length();
                    }
                }
            }
        }
        return new RecoveredHistory(toTurns(messages), metadata.model, metadata.modelProvider,
                metadata.reasoningEffort, metadata.cwd);
    }

    private static boolean isDuplicate(List<RecoveredMessage> messages, RecoveredMessage candidate) {
        if (messages.isEmpty()) {
            return false;
        }
        RecoveredMessage last = messages.get(messages.size() - 1);
        return last.role() == candidate.role() && last.text().equals(candidate.text());
    }

    private static List<RecoveredMessage> responseItem(Map<String, Object> payload) {
        if (!"message".equals(JsonValues.string(payload.get("type")))) {
            return List.of();
        }
        String role = JsonValues.string(payload.get("role"));
        String text = contentText(payload.get("content"));
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return List.of(new RecoveredMessage("user".equals(role) ? MessageRole.USER : MessageRole.ASSISTANT, text));
    }

    private static List<RecoveredMessage> eventMessage(Map<String, Object> payload) {
        String type = JsonValues.string(payload.get("type"));
        String text = firstNonBlank(
                JsonValues.string(payload.get("message")),
                JsonValues.string(payload.get("text")));
        if (text == null || text.isBlank()) {
            return List.of();
        }
        if ("user_message".equals(type)) {
            return List.of(new RecoveredMessage(MessageRole.USER, text));
        }
        if ("agent_message".equals(type) || "plan_update".equals(type)) {
            return List.of(new RecoveredMessage(MessageRole.ASSISTANT, text));
        }
        return List.of();
    }

    private static List<RecoveredMessage> compacted(Map<String, Object> payload) {
        ArrayList<RecoveredMessage> messages = new ArrayList<>();
        for (Object raw : JsonValues.array(payload.get("replacement_history"))) {
            messages.addAll(responseItem(JsonValues.object(raw)));
        }
        return messages;
    }

    private static String contentText(Object value) {
        StringBuilder out = new StringBuilder();
        for (Object raw : JsonValues.array(value)) {
            Map<String, Object> content = JsonValues.object(raw);
            String type = JsonValues.string(content.get("type"));
            if (!"input_text".equals(type) && !"output_text".equals(type) && !"text".equals(type)) {
                continue;
            }
            String text = JsonValues.string(content.get("text"));
            if (text == null || text.isBlank()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append('\n');
            }
            out.append(text);
        }
        return out.toString();
    }

    private static List<Map<String, Object>> toTurns(List<RecoveredMessage> messages) {
        ArrayList<Map<String, Object>> turns = new ArrayList<>();
        ArrayList<Map<String, Object>> items = null;
        int turnNumber = 0;
        for (RecoveredMessage message : messages) {
            if (message.role() == MessageRole.USER || items == null) {
                if (items != null && !items.isEmpty()) {
                    turns.add(turn("legacy-" + turnNumber++, items));
                }
                items = new ArrayList<>();
            }
            if (message.role() == MessageRole.USER) {
                items.add(Map.of(
                        "type", "userMessage",
                        "content", List.of(Map.of("type", "text", "text", message.text()))));
            } else {
                items.add(Map.of(
                        "type", "agentMessage",
                        "phase", "final_answer",
                        "text", message.text()));
            }
        }
        if (items != null && !items.isEmpty()) {
            turns.add(turn("legacy-" + turnNumber, items));
        }
        return List.copyOf(turns);
    }

    private static Map<String, Object> turn(String id, List<Map<String, Object>> items) {
        return Map.of(
                "id", id,
                "status", "completed",
                "itemsView", "full",
                "items", List.copyOf(items));
    }

    private static Path defaultCodexHome() {
        String configured = System.getenv("CODEX_HOME");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        String home = System.getProperty("user.home");
        return home == null || home.isBlank() ? null : Path.of(home).resolve(".codex");
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private enum MessageRole {
        USER,
        ASSISTANT
    }

    private record RecoveredMessage(MessageRole role, String text) {
        RecoveredMessage {
            role = role == null ? MessageRole.ASSISTANT : role;
            text = text == null ? "" : text.strip();
        }
    }

    private record RecoveredHistory(List<Map<String, Object>> turns, String model,
            String modelProvider, String reasoningEffort, String cwd) {
    }

    private static final class Metadata {
        private String model;
        private String modelProvider;
        private String reasoningEffort;
        private String cwd;

        private void acceptSession(Map<String, Object> payload) {
            modelProvider = firstNonBlank(modelProvider,
                    JsonValues.string(JsonValues.first(payload, "model_provider", "modelProvider")));
            cwd = firstNonBlank(cwd, JsonValues.string(payload.get("cwd")));
        }

        private void acceptTurnContext(Map<String, Object> payload) {
            model = firstNonBlank(JsonValues.string(payload.get("model")), model);
            reasoningEffort = firstNonBlank(
                    JsonValues.string(JsonValues.first(payload, "reasoning_effort", "reasoningEffort")),
                    reasoningEffort);
        }
    }
}
