package org.openphc.cce.edge.support;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.openphc.cce.common.event.CloudEventMessage;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The hand-off events of one referral, as the converter builds them from ONIX's audit records
 * (beckn-cce-converter.md sections 4 and 5), for tests that hand them to the matcher through
 * {@code MatcherDelivery}, as the converter does.
 *
 * <p>Each event's {@code time} is its {@code observedAt}, which the matcher takes as the time the step
 * was completed (R-17). A test places its referral in the past, so that the plans' deadlines, minutes
 * to days after placement, have already fallen when the SLA evaluator is run.
 */
public final class HandoffEvents {

    public static final String SEEKER_ID = "hmis-a.example.org";
    public static final String PROVIDER_ID = "hmis-b.example.org";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String referralId = UUID.randomUUID().toString();
    private final String transactionId = UUID.randomUUID().toString();
    private final OffsetDateTime placedAt;
    private final String urgency;

    private HandoffEvents(OffsetDateTime placedAt, String urgency) {
        this.placedAt = placedAt;
        this.urgency = urgency;
    }

    /**
     * A new referral of the given urgency, null for none, placed {@code minutesAgo} minutes ago. Every
     * event of it carries that urgency unless it says otherwise.
     */
    public static HandoffEvents referral(String urgency, long minutesAgo) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        return new HandoffEvents(now.minusMinutes(minutesAgo), urgency);
    }

    public String id() {
        return referralId;
    }

    /** The referral's Beckn {@code transactionId}, carried by each of its events. */
    public String transactionId() {
        return transactionId;
    }

    public OffsetDateTime placedAt() {
        return placedAt;
    }

    /** The {@code confirm} the seeker sent, acknowledged, at placement. */
    public Event confirm() {
        return new Event("confirm", "SENT").at(0);
    }

    /** The seeker's {@code cancel}, acknowledged. */
    public Event cancel() {
        return new Event("cancel", "SENT");
    }

    /** An answer the seeker received, acknowledged: {@code on_confirm}, {@code on_status} or {@code on_update}. */
    public Event answer(String action) {
        return new Event(action, "RECEIVED");
    }

    /** One hand-off event. Each has a message id of its own. */
    public final class Event {

        private final String action;
        private String direction;
        private String role = "SEEKER";
        private String outcome = "ACK";
        private String eventUrgency = urgency;
        private String lifecycleState;
        private String contractStatus;
        private String reasonCode;
        private OffsetDateTime observedAt = placedAt;
        private final String messageId = UUID.randomUUID().toString();

        private Event(String action, String direction) {
            this.action = action;
            this.direction = direction;
        }

        /** Observed this many minutes after placement. */
        public Event at(double minutesAfterPlacement) {
            observedAt = placedAt.plus((long) (minutesAfterPlacement * 60_000), ChronoUnit.MILLIS);
            return this;
        }

        public Event state(String value) {
            lifecycleState = value;
            return this;
        }

        public Event contractStatus(String value) {
            contractStatus = value;
            return this;
        }

        public Event reasonCode(String value) {
            reasonCode = value;
            return this;
        }

        public Event outcome(String value) {
            outcome = value;
            return this;
        }

        public Event urgency(String value) {
            eventUrgency = value;
            return this;
        }

        /** As the provider's installation records it: the other side of the exchange. */
        public Event atProvider() {
            role = "PROVIDER";
            direction = "SENT".equals(direction) ? "RECEIVED" : "SENT";
            return this;
        }

        public OffsetDateTime observedAt() {
            return observedAt;
        }

        /** The CloudEvent of beckn-cce-converter.md section 5. */
        public CloudEventMessage toCloudEvent() {
            String participant = "SEEKER".equals(role) ? SEEKER_ID : PROVIDER_ID;
            ObjectNode data = JSON.createObjectNode()
                    .put("schema", "cce-edge/handoff-event/1")
                    .put("participantId", participant)
                    .put("role", role)
                    .put("direction", direction)
                    .put("outcome", outcome)
                    .put("action", action)
                    .put("referralId", referralId)
                    .put("transactionId", transactionId)
                    .put("messageId", messageId)
                    .put("seekerId", SEEKER_ID)
                    .put("providerId", PROVIDER_ID)
                    .put("observedAt", observedAt.toString())
                    .put("adapter", ("SEEKER".equals(role) ? "bap:" : "bpp:") + participant + ":onix-test");
            putIfSet(data, "lifecycleState", lifecycleState);
            putIfSet(data, "contractStatus", contractStatus);
            putIfSet(data, "reasonCode", reasonCode);
            putIfSet(data, "urgency", eventUrgency);
            return CloudEventMessage.builder()
                    .specversion("1.0")
                    .id(action + "/" + messageId + "/" + direction + "/" + outcome)
                    .source(participant)
                    .type("network.sygnal.handoff." + action)
                    .subject(referralId)
                    .time(observedAt)
                    .datacontenttype("application/json")
                    .correlationid(transactionId)
                    .data(data)
                    .build();
        }

        private static void putIfSet(ObjectNode data, String field, String value) {
            if (value != null) {
                data.put(field, value);
            }
        }
    }
}
