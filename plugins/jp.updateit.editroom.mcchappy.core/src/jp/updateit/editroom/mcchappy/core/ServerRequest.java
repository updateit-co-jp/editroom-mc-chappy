package jp.updateit.editroom.mcchappy.core;

import java.util.Map;

public record ServerRequest(Object id, String method, Map<String, Object> params) {
}
