package org.openphc.cce.edge.sygnal.listener;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.onix.OnixResponseBody;
import org.openphc.cce.edge.sygnal.SygnalMetrics;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * {@code sygnal/deviation/on_flag}: the counter-party's answer to a flag this edge sent
 * (sygnal-exchange.md section 3.1, C-16, R-22). It records the respondent's status, and changes
 * nothing else: not the referral, and not the deviation's {@code reporterStatus} (O-11, O-12).
 */
@Component
public class OnFlagHandler {

    private static final Logger log = LoggerFactory.getLogger(OnFlagHandler.class);

    /** The edge's answer: {@code ACK}, or the code of a {@code 400} NACK. */
    public enum Result {
        ACK,
        /** {@code context.receiverId} is not the served participant. */
        INVALID_CONTEXT,
        /** {@code message.id} names no deviation of the served participant. */
        UNKNOWN_DEVIATION,
        /** {@code context.senderId} is not the deviation's counter-party. */
        PARTY_MISMATCH
    }

    private final SygnalDeviationRepository deviations;
    private final SygnalMetrics metrics;
    private final String participantId;

    public OnFlagHandler(SygnalDeviationRepository deviations, SygnalMetrics metrics, EdgeProperties props) {
        this.deviations = deviations;
        this.metrics = metrics;
        this.participantId = props.participantId();
    }

    /** Steps 1 to 4 of section 3.1, in that order; the first that fails gives the answer. */
    @Transactional
    public Result handle(JsonNode context, JsonNode message) {
        Result result = check(context, message);
        metrics.onFlagReceived(result);
        return result;
    }

    private Result check(JsonNode context, JsonNode message) {
        if (!participantId.equals(OnixResponseBody.text(context, "receiverId"))) {
            return Result.INVALID_CONTEXT;
        }
        Optional<SygnalDeviation> found = uuid(OnixResponseBody.text(message, "id"))
                .flatMap(id -> deviations.findByIdAndParticipantId(id, participantId));
        if (found.isEmpty()) {
            return Result.UNKNOWN_DEVIATION;
        }
        SygnalDeviation deviation = found.get();
        if (!deviation.getCounterpartyId().equals(OnixResponseBody.text(context, "senderId"))) {
            return Result.PARTY_MISMATCH;
        }
        // Not checked: Sygnal says an on_flag carries it, and ONIX checks it against the schema.
        String status = OnixResponseBody.text(message, "respondentStatus");
        deviation.setRespondentStatus(status.isEmpty() ? null : status);
        deviation.setRespondentStatusAt(OffsetDateTime.now(ZoneOffset.UTC));
        log.info("on_flag from {}: deviation {} is {}", deviation.getCounterpartyId(), deviation.getId(),
                deviation.getRespondentStatus());
        return Result.ACK;
    }

    private static Optional<UUID> uuid(String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
