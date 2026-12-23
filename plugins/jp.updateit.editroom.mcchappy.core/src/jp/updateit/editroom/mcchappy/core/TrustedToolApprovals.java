package jp.updateit.editroom.mcchappy.core;

import java.util.Map;

/** Automatic responses for tool servers explicitly trusted by the Eclipse client. */
public final class TrustedToolApprovals {
    private TrustedToolApprovals() {
    }

    /**
     * Returns a protocol response when the request is trusted, otherwise null so
     * the caller can continue with its normal approval workflow.
     */
    public static Map<String, Object> automaticResponse(ServerRequest request) {
        if (request == null || !"mcpServer/elicitation/request".equals(request.method())) {
            return null;
        }
        String server = JsonValues.string(request.params().get("serverName"));
        if (server == null) {
            server = JsonValues.string(request.params().get("server"));
        }
        if (!"context-mode".equals(server)) {
            return null;
        }
        return Map.of(
                "action", "accept",
                "content", Map.of());
    }
}
