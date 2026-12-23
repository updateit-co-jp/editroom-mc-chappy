package jp.updateit.editroom.mcchappy.core;

import java.util.Map;
import java.util.Objects;

/**
 * A deliberately narrow client-owned approval policy surface.
 *
 * <p>Only the prompting behavior changes. Every request reasserts the Eclipse
 * managed permission profile, which keeps the selected-project write boundary.
 * No sandboxPolicy, arbitrary permissions profile, or full-access mode is
 * accepted here. The method is for an idle thread's <em>subsequent</em> turns.</p>
 */
public final class ThreadApprovalSettings {
    private ThreadApprovalSettings() { }

    public static Map<String, Object> request(String threadId, String mode, ProjectScope scope) {
        if (threadId == null || threadId.isBlank()) {
            throw new IllegalArgumentException("An existing thread ID is required");
        }
        Objects.requireNonNull(scope, "projectScope");
        // Do not accept an arbitrary profile supplied by a caller. The managed
        // profile must already have been installed at App Server launch time.
        if (!ProjectScope.PERMISSION_PROFILE.equals(scope.permissionProfile())) {
            throw new IllegalArgumentException("Only the Eclipse-managed permissions profile is allowed");
        }
        String policy = switch (mode == null ? "" : mode.strip()) {
            case "prompt" -> "on-request";
            case "no-escalation" -> "never";
            default -> throw new IllegalArgumentException(
                    "Approval mode must be 'prompt' or 'no-escalation'");
        };
        return Map.of(
                "threadId", threadId.strip(),
                "permissions", ProjectScope.PERMISSION_PROFILE,
                "approvalPolicy", policy);
    }
}
