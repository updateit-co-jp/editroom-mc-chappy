package jp.updateit.editroom.mcchappy.core;

/** Mutating RPCs must not be retried even when the server reports overload. */
public final class JsonRpcOverloadRetryPolicyTestMain {
    private JsonRpcOverloadRetryPolicyTestMain() { }

    public static void main(String[] args) {
        for (String read : new String[] { "account/read", "account/rateLimits/read",
                "model/list", "thread/read", "thread/list", "thread/turns/list",
                "thread/items/list", "config/read", "skills/list" }) {
            require(JsonRpcConnection.isReadOnlyRequest(read), "Read RPC is not retryable: " + read);
        }
        for (String mutating : new String[] { "turn/start", "turn/steer",
                "turn/interrupt", "turn/settings/update", "thread/start",
                "thread/resume", "thread/fork", "thread/compact/start",
                "thread/settings/update", "item/fileChange/requestApproval",
                "account/login/start", "account/logout", "unknown/futureMethod" }) {
            require(!JsonRpcConnection.isReadOnlyRequest(mutating),
                    "Mutating or unknown RPC must not retry automatically: " + mutating);
        }
        System.out.println("JSON-RPC MUTATION RETRY POLICY TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
