package org.openphc.cce.edge.converter.event;

import java.time.OffsetDateTime;
import org.openphc.cce.common.event.CloudEventMessage;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wraps a hand-off event in the matcher's own {@code CloudEventMessage}, as the table of section 5
 * says. The properties the table leaves unset stay {@code null}.
 */
@Component
public class CloudEventBuilder {

    static final String SPEC_VERSION = "1.0";
    static final String TYPE_PREFIX = "network.sygnal.handoff.";

    private final JsonMapper json;

    public CloudEventBuilder(JsonMapper json) {
        this.json = json;
    }

    public CloudEventMessage build(HandoffEvent event) {
        return CloudEventMessage.builder()
                .specversion(SPEC_VERSION)
                .id(id(event))
                .source(event.participantId())
                .type(TYPE_PREFIX + event.action())
                .subject(event.referralId())
                .time(event.observedAt() == null ? null : OffsetDateTime.parse(event.observedAt()))
                .datacontenttype("application/json")
                .correlationid(event.transactionId())
                .data(json.valueToTree(event))
                .build();
    }

    /**
     * {@code <action>/<messageId>/<direction>/<outcome>}. With {@code source}, how the matcher spots a
     * repeated event. The action is in it because an {@code on_confirm} reuses its {@code confirm}'s
     * message id, and the outcome because a retried send that ends {@code ACK} after a
     * {@code NO_RESPONSE} is a separate event.
     */
    static String id(HandoffEvent event) {
        return event.action() + "/" + event.messageId() + "/" + event.direction() + "/" + event.outcome();
    }
}
