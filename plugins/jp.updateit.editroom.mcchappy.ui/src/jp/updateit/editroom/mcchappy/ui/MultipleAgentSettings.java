package jp.updateit.editroom.mcchappy.ui;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Immutable MULTIPLE-mode settings captured once when a team starts. Later
 * Preference changes apply to the next team only.
 *
 * @param workerModel blank = inherit the lead agent's model
 * @param workerEffort {@link PreferenceConstants#MULTIPLE_EFFORT_INHERIT}, blank = model default, or explicit
 * @param workerFast {@link PreferenceConstants#MULTIPLE_FAST_INHERIT}, {@code on} or {@code off}
 * @param advisorFast {@link PreferenceConstants#MULTIPLE_FAST_INHERIT}, {@code on} or {@code off}
 */
record MultipleAgentSettings(int maxWorkers, String workerModel, String workerEffort, String workerFast,
        String advisorModel, String advisorEffort, String advisorFast) {

    /** Model, reasoning effort and service tier actually sent for one role. Null effort = "model default"; null tier = server default. */
    record Resolved(String model, String effort, String serviceTier) {
        Resolved(String model, String effort) {
            this(model, effort, null);
        }

        String describe() {
            return (model == null || model.isBlank() ? "(default model)" : model)
                    + " / " + (effort == null || effort.isBlank() ? "model default" : effort)
                    + " / " + (serviceTier == null ? "standard" : serviceTier);
        }
    }

    /** Pre-Fast-mode shape: both roles inherit the lead's Fast mode. */
    MultipleAgentSettings(int maxWorkers, String workerModel, String workerEffort,
            String advisorModel, String advisorEffort) {
        this(maxWorkers, workerModel, workerEffort, PreferenceConstants.MULTIPLE_FAST_INHERIT,
                advisorModel, advisorEffort, PreferenceConstants.MULTIPLE_FAST_INHERIT);
    }

    MultipleAgentSettings {
        maxWorkers = PreferenceConstants.effectiveMultipleMaxWorkers(maxWorkers);
        workerModel = trimmed(workerModel);
        workerEffort = effortPreference(workerEffort);
        workerFast = fastPreference(workerFast);
        advisorModel = trimmed(advisorModel);
        advisorEffort = effortPreference(advisorEffort);
        advisorFast = fastPreference(advisorFast);
    }

    /** True when both roles name a model, so neither inherits the main picker's model. */
    boolean modelsFixed() {
        return !workerModel.isEmpty() && !advisorModel.isEmpty();
    }

    /** True when both roles set an explicit effort (none follows the lead's effort). */
    boolean effortsFixed() {
        return !PreferenceConstants.MULTIPLE_EFFORT_INHERIT.equals(workerEffort)
                && !PreferenceConstants.MULTIPLE_EFFORT_INHERIT.equals(advisorEffort);
    }

    /** True when both roles set an explicit Fast mode (none follows the lead's tier). */
    boolean fastFixed() {
        return !PreferenceConstants.MULTIPLE_FAST_INHERIT.equals(workerFast)
                && !PreferenceConstants.MULTIPLE_FAST_INHERIT.equals(advisorFast);
    }

    static MultipleAgentSettings defaults() {
        return new MultipleAgentSettings(PreferenceConstants.DEFAULT_MULTIPLE_MAX_WORKERS, "",
                PreferenceConstants.MULTIPLE_EFFORT_INHERIT, PreferenceConstants.MULTIPLE_FAST_INHERIT,
                "", PreferenceConstants.MULTIPLE_EFFORT_INHERIT, PreferenceConstants.MULTIPLE_FAST_INHERIT);
    }

    static MultipleAgentSettings from(org.eclipse.jface.preference.IPreferenceStore store) {
        if (store == null) return defaults();
        return new MultipleAgentSettings(
                store.getInt(PreferenceConstants.MULTIPLE_MAX_WORKERS),
                store.getString(PreferenceConstants.MULTIPLE_WORKER_MODEL),
                store.getString(PreferenceConstants.MULTIPLE_WORKER_EFFORT),
                store.getString(PreferenceConstants.MULTIPLE_WORKER_FAST),
                store.getString(PreferenceConstants.MULTIPLE_ADVISOR_MODEL),
                store.getString(PreferenceConstants.MULTIPLE_ADVISOR_EFFORT),
                store.getString(PreferenceConstants.MULTIPLE_ADVISOR_FAST));
    }

    Resolved worker(String leadModel, String leadEffort) {
        return worker(leadModel, leadEffort, null);
    }

    Resolved advisor(String leadModel, String leadEffort) {
        return advisor(leadModel, leadEffort, null);
    }

    /**
     * @param leadServiceTier the lead turn's service tier (e.g. {@code priority}), inherited when the role is set to inherit
     * Fast mode for the role: {@code on} = priority, {@code off} = standard, otherwise the lead's tier.
     */
    Resolved worker(String leadModel, String leadEffort, String leadServiceTier) {
        return resolve(workerModel, workerEffort, workerFast, leadModel, leadEffort, leadServiceTier);
    }

    Resolved advisor(String leadModel, String leadEffort, String leadServiceTier) {
        return resolve(advisorModel, advisorEffort, advisorFast, leadModel, leadEffort, leadServiceTier);
    }

    /**
     * Validates explicit models against the loaded model/list result. An explicitly
     * selected model that is not available is an error; it is never silently replaced.
     *
     * @param availableEfforts model id -> supported reasoning efforts (empty list = unknown)
     * @return null when valid, otherwise a user-facing message
     */
    String validate(Collection<String> availableModels, Map<String, List<String>> availableEfforts) {
        String worker = validateRole("worker", workerModel, workerEffort, availableModels, availableEfforts);
        return worker != null ? worker
                : validateRole("advisor", advisorModel, advisorEffort, availableModels, availableEfforts);
    }

    private static String validateRole(String role, String model, String effort,
            Collection<String> models, Map<String, List<String>> efforts) {
        if (model.isEmpty() || models == null || models.isEmpty()) {
            return null; // Inherited, or the list is not loaded: the App Server validates at thread/start.
        }
        if (!models.contains(model)) {
            return "The MULTIPLE " + role + " model '" + model + "' is not available for this account. "
                    + "Select another model in Preferences > MC-Chappy > Multiple agents.";
        }
        List<String> supported = efforts == null ? null : efforts.get(model);
        if (!effort.isEmpty() && !PreferenceConstants.MULTIPLE_EFFORT_INHERIT.equals(effort)
                && supported != null && !supported.isEmpty() && !supported.contains(effort)) {
            return "The MULTIPLE " + role + " reasoning effort '" + effort + "' is not supported by '"
                    + model + "'. Supported: " + String.join(", ", supported) + ".";
        }
        return null;
    }

    private static Resolved resolve(String model, String effort, String fast,
            String leadModel, String leadEffort, String leadServiceTier) {
        Resolved base = resolveModelAndEffort(model, effort, leadModel, leadEffort);
        return new Resolved(base.model(), base.effort(), resolveServiceTier(fast, leadServiceTier));
    }

    /** "on" = priority, "off" = explicit default tier, otherwise inherit the lead's tier. */
    static String resolveServiceTier(String fast, String leadServiceTier) {
        if (PreferenceConstants.MULTIPLE_FAST_ON.equals(fast)) return "priority";
        if (PreferenceConstants.MULTIPLE_FAST_OFF.equals(fast)) return "default";
        return blankToNull(leadServiceTier);
    }

    private static Resolved resolveModelAndEffort(String model, String effort, String leadModel, String leadEffort) {
        boolean inheritModel = model.isEmpty();
        String resolvedModel = inheritModel ? blankToNull(leadModel) : model;
        String resolvedEffort;
        if (PreferenceConstants.MULTIPLE_EFFORT_INHERIT.equals(effort)) {
            // An explicit, different model may not support the lead's effort.
            resolvedEffort = inheritModel || model.equals(leadModel) ? blankToNull(leadEffort) : null;
        } else {
            resolvedEffort = blankToNull(effort);
        }
        return new Resolved(resolvedModel, resolvedEffort);
    }

    private static String fastPreference(String value) {
        String trimmed = trimmed(value);
        return PreferenceConstants.MULTIPLE_FAST_ON.equals(trimmed) || PreferenceConstants.MULTIPLE_FAST_OFF.equals(trimmed)
                ? trimmed : PreferenceConstants.MULTIPLE_FAST_INHERIT;
    }

    private static String effortPreference(String value) {
        String trimmed = trimmed(value);
        return trimmed.isEmpty() || PreferenceConstants.MULTIPLE_EFFORT_INHERIT.equals(trimmed)
                || trimmed.matches("[A-Za-z0-9_-]{1,32}") ? trimmed : PreferenceConstants.MULTIPLE_EFFORT_INHERIT;
    }

    private static String trimmed(String value) {
        return value == null ? "" : value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
