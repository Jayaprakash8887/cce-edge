package org.openphc.cce.edge.sygnal.deviation;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A row of {@code sygnal_deviation}: one Sygnal deviation the edge raised, for one breached step
 * (sygnal-exchange.md section 4, D-12).
 *
 * @param id     the report's {@code id}, repeated by every flag about this deviation
 * @param report the last report sent, without the envelope
 */
public record SygnalDeviation(
        UUID id,
        String participantId,
        String counterpartyId,
        String referralId,
        UUID stepInstanceId,
        String deviationType,
        String severity,
        String expectedState,
        String observedState,
        String reporterStatus,
        String respondentStatus,
        OffsetDateTime respondentStatusAt,
        OffsetDateTime escalatedAt,
        JsonNode report,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static final String OPEN = "OPEN";
    public static final String CLOSED = "CLOSED";
}
