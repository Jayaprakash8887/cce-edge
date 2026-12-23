package org.openphc.cce.edge.converter.event;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.converter.event.HandoffEvent.EvidenceHash;
import org.openphc.cce.edge.converter.event.HandoffEvent.Outcome;
import org.openphc.cce.edge.converter.event.HandoffEvent.Role;
import org.openphc.cce.edge.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.edge.converter.record.AuditRecord;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Builds the hand-off event of section 4 from a record the filter kept.
 *
 * <p>It reads the body at the named paths of {@link #BODY_PATHS} only, and copies each value as ONIX
 * exported it (CR-11). Nothing here serialises the body or a part of it: whatever else the body holds,
 * patient data included, never reaches the event. It checks no value either: ONIX validates each
 * message (A-9).
 */
@Component
public class HandoffEventBuilder {

    static final String ACTION = "context.action";
    static final String MESSAGE_ID = "context.messageId";
    static final String TRANSACTION_ID = "context.transactionId";
    static final String BAP_ID = "context.bapId";
    static final String BPP_ID = "context.bppId";
    static final String CONTRACT_ID = "message.contract.id";
    static final String COORDINATION_ID = "message.contract.contractAttributes.coordinationId";
    static final String CONTRACT_STATUS = "message.contract.status.code";
    static final String LIFECYCLE_STATE = "message.contract.contractAttributes.lifecycleState";
    static final String URGENCY = "message.contract.contractAttributes.clinicalUrgencyTier";
    static final String REASON_CODE = "message.contract.contractAttributes.deviation.reasonCode.code";

    /**
     * Every body path the builder reads. ONIX's audit fields file lists exactly these for each hand-off
     * action (section 7), which AuditFieldsTest checks.
     */
    public static final List<String> BODY_PATHS = List.of(ACTION, MESSAGE_ID, TRANSACTION_ID, BAP_ID, BPP_ID,
            CONTRACT_ID, COORDINATION_ID, CONTRACT_STATUS, LIFECYCLE_STATE, URGENCY, REASON_CODE);

    private final String participantId;

    public HandoffEventBuilder(EdgeProperties properties) {
        this.participantId = properties.participantId();
    }

    public HandoffEvent build(Handoff handoff) {
        AuditRecord record = handoff.record();
        JsonNode body = handoff.body();
        String bapId = text(body, BAP_ID);
        String coordinationId = text(body, COORDINATION_ID);
        return new HandoffEvent(
                HandoffEvent.SCHEMA,
                participantId,
                participantId.equals(bapId) ? Role.SEEKER : Role.PROVIDER,
                handoff.direction(),
                outcome(record.statusCode()),
                text(body, ACTION),
                coordinationId != null ? coordinationId : text(body, CONTRACT_ID),
                text(body, TRANSACTION_ID),
                text(body, MESSAGE_ID),
                bapId,
                text(body, BPP_ID),
                text(body, LIFECYCLE_STATE),
                text(body, CONTRACT_STATUS),
                text(body, URGENCY),
                text(body, REASON_CODE),
                observedAt(record.time()),
                record.checkSum() == null || record.checkSum().isEmpty()
                        ? null
                        : new EvidenceHash(EvidenceHash.SHA_256, record.checkSum()),
                record.parentId());
    }

    /**
     * Section 4: {@code ACK} for 200 to 299; {@code NO_RESPONSE} for 408, 429, and 500 and above;
     * {@code NACK} for any other 400 to 499. Any other code, or none, counts as {@code NACK}: ONIX
     * v1.9.4 always writes one, starting from 200, so this does not happen.
     */
    static Outcome outcome(Integer status) {
        if (status == null) {
            return Outcome.NACK;
        }
        if (status >= 200 && status <= 299) {
            return Outcome.ACK;
        }
        if (status == 408 || status == 429 || status >= 500) {
            return Outcome.NO_RESPONSE;
        }
        return Outcome.NACK;
    }

    /** RFC 3339 in UTC, to the precision ONIX gave. */
    private static String observedAt(Instant time) {
        return time == null ? null : DateTimeFormatter.ISO_INSTANT.format(time);
    }

    /** The value at a dotted path, as text, or {@code null} when it is absent or not a single value. */
    private static String text(JsonNode body, String path) {
        JsonNode node = body;
        for (String name : path.split("\\.")) {
            node = node.path(name);
        }
        return node.isValueNode() && !node.isNull() ? node.asString() : null;
    }
}
