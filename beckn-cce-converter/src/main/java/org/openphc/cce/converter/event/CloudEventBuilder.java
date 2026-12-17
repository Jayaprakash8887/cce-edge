package org.openphc.cce.converter.event;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Wraps a hand-off event in the matcher's CloudEvent, as the table of section 5 says. */
@Component
public class CloudEventBuilder {

    static final String SPEC_VERSION = "1.0";
    static final String TYPE_PREFIX = "network.sygnal.handoff.";

    private final JsonMapper json;

    public CloudEventBuilder(JsonMapper json) {
        this.json = json;
    }

    public CloudEventMessage build(HandoffEvent event) {
        return new CloudEventMessage(
                SPEC_VERSION,
                id(event),
                event.participantId(),
                TYPE_PREFIX + event.action(),
                event.referralId(),
                event.observedAt(),
                "application/json",
                event.transactionId(),
                json.valueToTree(event));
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
