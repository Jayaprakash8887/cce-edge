package org.openphc.cce.edge.sygnal.report;

import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

/**
 * A completed step instance of a referral, and the hand-off event that completed it: the {@code data}
 * of its {@code matcher_event_log} row, or null when it has none.
 */
public record CompletedStep(String actionId, String requiredBehavior, OffsetDateTime completedAt, JsonNode event) {
}
