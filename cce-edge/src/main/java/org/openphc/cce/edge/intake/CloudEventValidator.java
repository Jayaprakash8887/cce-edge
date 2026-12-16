package org.openphc.cce.edge.intake;

import org.openphc.cce.common.event.CloudEventMessage;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The checks of cce-edge-service.md section 7, in order. The first that fails is reported by the name
 * of its field, never with the field's value.
 */
@Component
public class CloudEventValidator {

    static final String SPEC_VERSION = "1.0";
    static final String HANDOFF_SCHEMA = "cce-edge/handoff-event/1";

    /** @throws InvalidEventException naming the first field that fails */
    public void validate(CloudEventMessage event) {
        if (!SPEC_VERSION.equals(event.getSpecversion())) {
            throw new InvalidEventException("specversion");
        }
        requireText(event.getId(), "id");
        requireText(event.getSource(), "source");
        requireText(event.getSubject(), "subject");
        if (event.getTime() == null) {
            throw new InvalidEventException("time");
        }
        JsonNode data = event.getData();
        if (data == null || !data.isObject()) {
            throw new InvalidEventException("data");
        }
        JsonNode schema = data.get("schema");
        if (schema == null || !schema.isString() || !HANDOFF_SCHEMA.equals(schema.asString())) {
            throw new InvalidEventException("data.schema");
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidEventException(field);
        }
    }

    /** An event that fails a check, named by its field. Answered {@code 400} {@code INVALID_EVENT}. */
    public static class InvalidEventException extends RuntimeException {

        private final String field;

        public InvalidEventException(String field) {
            super("Invalid event: " + field);
            this.field = field;
        }

        public String getField() {
            return field;
        }
    }
}
