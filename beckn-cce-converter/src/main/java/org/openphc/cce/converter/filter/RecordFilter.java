package org.openphc.cce.converter.filter;

import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.converter.config.ConverterProperties;
import org.openphc.cce.converter.event.HandoffEvent.Direction;
import org.openphc.cce.converter.metrics.ConverterMetrics;
import org.openphc.cce.converter.record.AuditRecord;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The rules of section 3.2, applied in their order: CR-3, CR-4, CR-6, CR-7. A record either is skipped,
 * and counted under its reason (CR-12), or is a hand-off of the served facility, with the event's
 * direction (CR-7).
 *
 * <p>The body is parsed, but never logged, not even in part (CR-11): a log line names the record by its
 * attributes only, not even by its action. A parse error's message is not logged either, because it
 * can quote the body.
 */
@Slf4j
@Component
public class RecordFilter {

    private final JsonMapper json;
    private final ConverterMetrics metrics;
    private final Set<String> handoffActions;
    private final String participantId;

    public RecordFilter(JsonMapper json, ConverterMetrics metrics, ConverterProperties properties) {
        this.json = json;
        this.metrics = metrics;
        this.handoffActions = Set.copyOf(properties.converter().handoffActions());
        this.participantId = properties.converter().participantId();
    }

    /** What the rules decided for one record. */
    public sealed interface Result permits Skipped, Handoff {
    }

    /** The record does not concern the edge. */
    public record Skipped(SkipReason reason) implements Result {
    }

    /**
     * The record is a hand-off of the served facility.
     *
     * @param body      the parsed body, for the builder to read its named paths from
     * @param direction {@code SENT} if the served facility is the sender, {@code RECEIVED} if the receiver
     */
    public record Handoff(AuditRecord record, JsonNode body, String action, Direction direction) implements Result {
    }

    public Result apply(AuditRecord record) {
        metrics.recordReceived();
        if (!record.isRequest()) {
            return skip(SkipReason.NOT_A_REQUEST, record);
        }
        JsonNode body = parse(record.body());
        JsonNode action = body == null ? null : body.path("context").path("action");
        if (action == null || !action.isString() || action.asString().isBlank()) {
            return skip(SkipReason.NOT_AN_AUDIT_RECORD, record);
        }
        if (!handoffActions.contains(action.asString())) {
            return skip(SkipReason.NOT_A_HANDOFF, record);
        }
        Direction direction;
        if (participantId.equals(record.senderId())) {
            direction = Direction.SENT;
        } else if (participantId.equals(record.receiverId())) {
            direction = Direction.RECEIVED;
        } else {
            return skip(SkipReason.UNKNOWN_PARTICIPANT, record);
        }
        return new Handoff(record, body, action.asString(), direction);
    }

    private JsonNode parse(String body) {
        if (body == null) {
            return null;
        }
        try {
            JsonNode node = json.readTree(body);
            return node != null && node.isObject() ? node : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    private Skipped skip(SkipReason reason, AuditRecord record) {
        metrics.recordSkipped(reason);
        if (log.isDebugEnabled()) {
            log.debug("Skipped {}: direction={} sender={} receiver={} status={} checkSum={}", reason,
                    record.direction(), record.senderId(), record.receiverId(), record.statusCode(),
                    record.checkSum());
        }
        return new Skipped(reason);
    }
}
