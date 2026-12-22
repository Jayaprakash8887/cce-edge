package org.openphc.cce.edge.converter.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * The hand-off event of section 4: one hand-off message, as a flat JSON object with only these fields.
 * Its schema is docs/contracts/schemas/handoff-event.schema.json, which is closed. An absent optional
 * field is left out of the JSON.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"schema", "participantId", "role", "direction", "outcome", "action", "referralId",
        "transactionId", "messageId", "seekerId", "providerId", "lifecycleState", "contractStatus", "urgency",
        "reasonCode", "observedAt", "evidenceHash", "adapter"})
public record HandoffEvent(
        String schema,
        String participantId,
        Role role,
        Direction direction,
        Outcome outcome,
        String action,
        String referralId,
        String transactionId,
        String messageId,
        String seekerId,
        String providerId,
        String lifecycleState,
        String contractStatus,
        String urgency,
        String reasonCode,
        String observedAt,
        EvidenceHash evidenceHash,
        String adapter) {

    public static final String SCHEMA = "cce-edge/handoff-event/1";

    /** {@code SEEKER} when the served facility is the BAP side, {@code PROVIDER} when the BPP side. */
    public enum Role { SEEKER, PROVIDER }

    /** {@code SENT} when the served facility sent the message, {@code RECEIVED} otherwise (CR-7). */
    public enum Direction { SENT, RECEIVED }

    /** From {@code http.response.status_code}: see {@link HandoffEventBuilder#outcome(Integer)}. */
    public enum Outcome { ACK, NACK, NO_RESPONSE }

    /** From {@code checkSum}: SHA-256 of the request body. */
    @JsonPropertyOrder({"algorithm", "value"})
    public record EvidenceHash(String algorithm, String value) {

        public static final String SHA_256 = "SHA-256";
    }
}
