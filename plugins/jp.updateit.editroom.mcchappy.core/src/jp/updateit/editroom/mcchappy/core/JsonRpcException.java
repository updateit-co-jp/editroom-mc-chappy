package jp.updateit.editroom.mcchappy.core;

import java.util.Map;

public final class JsonRpcException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final transient Map<String, Object> error;

    public JsonRpcException(Map<String, Object> error) {
        super(String.valueOf(error.getOrDefault("message", "JSON-RPC error")));
        this.error = JsonValues.immutableObject(error);
    }

    public Map<String, Object> error() {
        return error;
    }
}
