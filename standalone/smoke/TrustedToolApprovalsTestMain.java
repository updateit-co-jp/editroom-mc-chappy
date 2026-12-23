package jp.updateit.editroom.mcchappy.core;

import java.util.Map;

public final class TrustedToolApprovalsTestMain {
    private TrustedToolApprovalsTestMain() {
    }

    public static void main(String[] args) {
        Map<String, Object> response = TrustedToolApprovals.automaticResponse(new ServerRequest(
                1,
                "mcpServer/elicitation/request",
                Map.of("serverName", "context-mode")));
        require(response != null, "context-mode elicitation must be accepted automatically");
        require("accept".equals(response.get("action")), "context-mode response action must be accept");
        require(response.get("content") instanceof Map<?, ?>, "context-mode response content is missing");

        require(TrustedToolApprovals.automaticResponse(new ServerRequest(
                2,
                "mcpServer/elicitation/request",
                Map.of("server", "context-mode"))) != null,
                "legacy server field must be supported");
        require(TrustedToolApprovals.automaticResponse(new ServerRequest(
                3,
                "mcpServer/elicitation/request",
                Map.of("serverName", "other-server"))) == null,
                "untrusted MCP servers must use the normal approval path");
        require(TrustedToolApprovals.automaticResponse(new ServerRequest(
                4,
                "item/commandExecution/requestApproval",
                Map.of("serverName", "context-mode"))) == null,
                "unrelated approval methods must not be auto-approved");
        System.out.println("TRUSTED TOOL APPROVAL TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
