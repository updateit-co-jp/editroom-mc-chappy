package jp.updateit.editroom.mcchappy.ui;

import java.util.List;

/**
 * Keeps execution-time model settings owned by the Eclipse UI.
 *
 * Preferences choose the initial UI state only. Once the user has a visible
 * selection, thread/start and thread/resume responses must not silently replace
 * it before turn/start is sent.
 */
final class ExecutionSettingsPolicy {
    private ExecutionSettingsPolicy() {
    }

    static Selection requested(String model, String reasoningEffort) {
        return new Selection(model, reasoningEffort);
    }

    static Selection afterThreadHandshake(
            Selection requested, String reportedModel, String reportedReasoningEffort) {
        if (requested == null) {
            throw new IllegalArgumentException("requested selection must not be null");
        }
        // The handshake response describes the thread's current/persisted state.
        // The UI selection is the authoritative override for the next turn.
        return requested;
    }

    static String chooseEffort(
            String requestedEffort,
            boolean explicitModelDefault,
            String modelDefault,
            List<String> supportedEfforts,
            boolean allowUnknownHistoricalEffort) {
        if (explicitModelDefault) {
            return null;
        }
        String requested = normalize(requestedEffort);
        List<String> supported = supportedEfforts == null ? List.of() : supportedEfforts;
        if (requested != null && (allowUnknownHistoricalEffort || containsIgnoreCase(supported, requested))) {
            return requested;
        }
        String declaredDefault = normalize(modelDefault);
        if (declaredDefault != null) {
            return declaredDefault;
        }
        return null;
    }

    private static boolean containsIgnoreCase(List<String> values, String expected) {
        for (String value : values) {
            if (value != null && value.equalsIgnoreCase(expected)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    record Selection(String model, String reasoningEffort) {
        Selection {
            model = normalize(model);
            reasoningEffort = normalize(reasoningEffort);
        }
    }
}
