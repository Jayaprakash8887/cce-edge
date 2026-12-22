package org.openphc.cce.edge.onix;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The Ack and Nack bodies of Sygnal v0.9 ({@code AckResponse}, {@code NackResponse}). */
class MessageFactoryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MESSAGE_ID = "7c1d2e3f-4a5b-4c6d-8e9f-0a1b2c3d4e5f";

    private final MessageFactory factory = new MessageFactory(JSON);

    @Test
    void anAckCarriesTheMessageId() {
        assertThat(factory.ack(MESSAGE_ID)).isEqualTo(JSON.readTree(
                "{\"message\":{\"status\":\"ACK\",\"messageId\":\"" + MESSAGE_ID + "\"}}"));
    }

    @Test
    void aNackCarriesTheMessageIdAndTheError() {
        assertThat(factory.nack(MESSAGE_ID, "30001", "Unknown deviation")).isEqualTo(JSON.readTree(
                "{\"message\":{\"status\":\"NACK\",\"messageId\":\"" + MESSAGE_ID + "\","
                        + "\"error\":{\"code\":\"30001\",\"message\":\"Unknown deviation\"}}}"));
    }

    /** The schema wants a UUID: a missing or malformed message id is replaced by a new one. */
    @Test
    void aMessageIdThatIsNotAUuidIsReplaced() {
        for (String messageId : new String[] {null, "", "m-1", "1-1-1-1-1"}) {
            ObjectNode ack = factory.ack(messageId);
            ObjectNode nack = factory.nack(messageId, "30000", "Bad request");

            assertThat(MessageIds.isUuid(ack.path("message").path("messageId").asString())).as(messageId).isTrue();
            assertThat(MessageIds.isUuid(nack.path("message").path("messageId").asString())).as(messageId).isTrue();
        }
        assertThat(MessageIds.isUuid(MESSAGE_ID.toUpperCase())).isTrue();
    }
}
