package org.openphc.cce.edge.onix;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

/**
 * The Ack and Nack bodies the edge answers Sygnal requests with: {@code MessageFactory.ack} and
 * {@code nack} of {@code cce-beckn-service} (C-15). Its other messages are not copied.
 */
@Component
public class MessageFactory {

    private final ObjectMapper mapper;

    public MessageFactory(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** The body of an Ack. */
    public ObjectNode ack(String messageId) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode m = root.putObject("message");
        m.put("status", "ACK");
        m.put("messageId", MessageIds.uuidOrRandom(messageId));
        return root;
    }

    /** The body of a Nack (4xx) or of a server error (5xx). Sygnal uses the same shape for both. */
    public ObjectNode nack(String messageId, String code, String message) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode m = root.putObject("message");
        m.put("status", "NACK");
        m.put("messageId", MessageIds.uuidOrRandom(messageId));
        ObjectNode error = m.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return root;
    }
}
