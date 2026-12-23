package org.openphc.cce.edge.sygnal.listener;

import org.openphc.cce.edge.onix.OnixResponseBody;
import org.openphc.cce.edge.sygnal.listener.OnFlagHandler.Result;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Sygnal listener (C-16, sygnal-exchange.md section 3). {@link SygnalPortConfig} sends every
 * request on the Sygnal port here, whatever its path, and serves this path on no other port. The
 * message is handled by its {@code context.action} (D-20); the listener takes only
 * {@code sygnal/deviation/on_flag}. A flag goes to the HMIS, not the edge (D-23, R-21).
 *
 * <p>A refusal is always a {@code 400} with a NACK body, never a {@code 2xx}, so that the sender's
 * ONIX records it as refused.
 */
@RestController
public class SygnalListenerController {

    /** The listener's path inside the application. No client uses it: see {@link SygnalPortConfig}. */
    public static final String PATH = "/internal/sygnal-listener";

    static final String ON_FLAG = "sygnal/deviation/on_flag";

    private final OnFlagHandler onFlag;
    private final JsonMapper json;

    public SygnalListenerController(OnFlagHandler onFlag, JsonMapper json) {
        this.onFlag = onFlag;
        this.json = json;
    }

    @PostMapping(path = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ObjectNode> receive(@RequestBody(required = false) byte[] body) {
        JsonNode request = OnixResponseBody.parseOrNull(json, body);
        JsonNode context = request == null ? null : request.get("context");
        String messageId = OnixResponseBody.text(context, "messageId");
        if (context == null || !context.isObject()) {
            return nack(messageId, Result.INVALID_CONTEXT, "The message has no context");
        }
        String action = OnixResponseBody.text(context, "action");
        if (!ON_FLAG.equals(action)) {
            return nack(messageId, Result.INVALID_CONTEXT, "The edge takes only " + ON_FLAG + ", not '"
                    + action + "'");
        }
        Result result = onFlag.handle(context, request.get("message"));
        return switch (result) {
            case ACK -> ResponseEntity.ok(ack(messageId, "ACK"));
            case INVALID_CONTEXT -> nack(messageId, result, "context.receiverId is not this facility");
            case UNKNOWN_DEVIATION -> nack(messageId, result, "message.id names no deviation this facility raised");
            case PARTY_MISMATCH -> nack(messageId, result, "context.senderId is not the deviation's counter-party");
        };
    }

    private ResponseEntity<ObjectNode> nack(String messageId, Result code, String reason) {
        ObjectNode body = ack(messageId, "NACK");
        ObjectNode error = ((ObjectNode) body.get("message")).putObject("error");
        error.put("code", code.name());
        error.put("message", reason);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    /** Sygnal's {@code Ack} body; {@code messageId} echoes the request's, and is left out when it had none. */
    private ObjectNode ack(String messageId, String status) {
        ObjectNode body = json.createObjectNode();
        ObjectNode message = body.putObject("message");
        message.put("status", status);
        if (!messageId.isEmpty()) {
            message.put("messageId", messageId);
        }
        return body;
    }
}
