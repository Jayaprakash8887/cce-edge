package org.openphc.cce.edge.support;

import org.openphc.cce.sla.service.SlaTransitionEvaluator;

/**
 * Runs the reused SLA evaluator when a test asks, rather than on its schedule.
 *
 * <p>The test profile sets {@code cce.sla.poll-interval-ms} to a day, so the scheduled poll runs once
 * as the application starts and not again during the tests. A test hands a referral's events to the
 * matcher first and judges after: a poll between two of its events could judge a step the next event
 * completes, and the outcome would depend on timing.
 */
public final class SlaRunner {

    private final SlaTransitionEvaluator evaluator;

    public SlaRunner(SlaTransitionEvaluator evaluator) {
        this.evaluator = evaluator;
    }

    /** Judges every SLA transition that is due now, as the scheduled poll would, until none is left. */
    public void judgeDue() {
        while (evaluator.evaluateDue() > 0) {
            // A cycle stops at its batch limit; run until a cycle finds nothing due.
        }
    }
}
