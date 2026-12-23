package jp.updateit.editroom.mcchappy.core;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

public interface JsonRpcListener {
    default void onNotification(String method, Map<String, Object> params) {
    }

    default CompletableFuture<Object> onServerRequest(ServerRequest request) {
        return CompletableFuture.completedFuture(Map.of("decision", "decline"));
    }

    default void onStderr(String line) {
    }

    default void onProtocolError(String line, Throwable error) {
    }

    default void onClosed(int exitCode, Throwable cause) {
    }
}
