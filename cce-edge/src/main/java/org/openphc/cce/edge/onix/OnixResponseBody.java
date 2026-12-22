package org.openphc.cce.edge.onix;

import tools.jackson.core.JacksonException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Null-safe reading of the JSON body of an answer from ONIX. {@code Json} in {@code cce-beckn-service}
 * (C-15).
 */
public final class OnixResponseBody {

    private OnixResponseBody() {
    }

    /** The text of a field, or an empty string when the field is missing or not text. */
    public static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v != null && v.isString() ? v.asString() : "";
    }

    /**
     * The body of an answer from another service, or null when it is empty or not JSON. The status
     * code decides what the answer means. The body only adds a reason, so a bad body is not an error.
     */
    public static JsonNode parseOrNull(ObjectMapper mapper, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return mapper.readTree(bytes);
        } catch (JacksonException e) {
            return null;
        }
    }
}
