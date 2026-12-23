package org.openphc.cce.edge.sygnal.notifier;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.plan.StepExtras;
import org.openphc.cce.edge.sygnal.SygnalMetrics;
import org.openphc.cce.edge.sygnal.SygnalMetrics.Withheld;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation.ReporterStatus;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviationRepository;
import org.openphc.cce.edge.sygnal.outbox.OutboxRepository;
import org.openphc.cce.edge.sygnal.report.DeviationReportBuilder;
import org.openphc.cce.edge.sygnal.report.DeviationReportBuilder.Facts;
import org.openphc.cce.edge.sygnal.report.FlagMessageFactory;
import org.openphc.cce.edge.sygnal.report.ReferralReader;
import org.openphc.cce.edge.sygnal.report.ReferralReader.BreachedStep;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * Pass 1 of the deviation notifier (sygnal-exchange.md section 2.1): one new {@code deviation} row,
 * handled by the first line of the section's table that fits, and then marked reported. The caller
 * gives the transaction; the Sygnal deviation, its queued flags and {@code reported_at} are written in
 * it together (R-24).
 */
@Component
public class NewDeviationRowHandler {

    private static final Logger log = LoggerFactory.getLogger(NewDeviationRowHandler.class);

    /** A {@code deviation} row the SLA evaluator or the matcher wrote. */
    record DeviationRow(UUID id, UUID stepInstanceId, String type, OffsetDateTime detectedAt) {
    }

    /**
     * Handling the row failed for a reason other than the database: the edge's own error. The caller
     * marks the row reported in a new transaction, so that it is not claimed first at every run.
     */
    static final class RowFailed extends RuntimeException {

        final UUID rowId;

        RowFailed(DeviationRow row, RuntimeException cause) {
            super("deviation " + row.id() + " (" + row.type() + ") could not be handled", cause);
            this.rowId = row.id();
        }
    }

    private final JdbcClient jdbc;
    private final ReferralReader referrals;
    private final DeviationReportBuilder reports;
    private final FlagMessageFactory flags;
    private final SygnalDeviationRepository deviations;
    private final OutboxRepository outbox;
    private final SygnalMetrics metrics;
    private final String caseManagement;

    public NewDeviationRowHandler(JdbcClient jdbc, ReferralReader referrals, DeviationReportBuilder reports,
                         FlagMessageFactory flags, SygnalDeviationRepository deviations, OutboxRepository outbox,
                         SygnalMetrics metrics, EdgeProperties props) {
        this.jdbc = jdbc;
        this.referrals = referrals;
        this.reports = reports;
        this.flags = flags;
        this.deviations = deviations;
        this.outbox = outbox;
        this.metrics = metrics;
        this.caseManagement = props.caseManagement().participantId();
    }

    /** In the caller's transaction: claims one new row, handles it, and marks it. False when none is left. */
    public boolean handleNext() {
        Optional<DeviationRow> claimed = claim();
        claimed.ifPresent(row -> {
            try {
                handle(row);
            } catch (DataAccessException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new RowFailed(row, e);
            }
            markReported(row.id());
        });
        return claimed.isPresent();
    }

    /** In the caller's transaction. */
    void markReported(UUID rowId) {
        jdbc.sql("UPDATE deviation SET reported_at = now() WHERE id = :id").param("id", rowId).update();
    }

    /**
     * The oldest row not yet handled, locked; rows another notifier holds are skipped (N-5). A
     * {@code MISSED} row waits until its step's {@code OVERDUE} row is handled, so that the deviation
     * it escalates exists.
     */
    private Optional<DeviationRow> claim() {
        return jdbc.sql("""
                        SELECT d.id, d.step_instance_id, d.deviation_type, d.detected_at
                          FROM deviation d
                         WHERE d.reported_at IS NULL
                           AND NOT (d.deviation_type = 'MISSED' AND EXISTS (
                                 SELECT 1 FROM deviation o
                                  WHERE o.step_instance_id = d.step_instance_id
                                    AND o.deviation_type = 'OVERDUE' AND o.reported_at IS NULL))
                         ORDER BY d.detected_at, d.id
                         LIMIT 1
                         FOR UPDATE SKIP LOCKED""")
                .query((rs, i) -> new DeviationRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, OffsetDateTime.class)))
                .optional();
    }

    private void handle(DeviationRow row) {
        if ("ORDER_VIOLATION".equals(row.type())) {
            // Recorded, not sent (D-13).
            return;
        }
        BreachedStep step = referrals.step(row.stepInstanceId())
                .orElseThrow(() -> new IllegalStateException("No step_instance " + row.stepInstanceId()));
        Optional<StepExtras> extras = referrals.extras(step);
        if (extras.isEmpty() || !extras.get().hasDeadline()) {
            withhold(row, step, Withheld.NO_DEADLINE);
        } else if (referrals.hasEnded(step)) {
            withhold(row, step, Withheld.REFERRAL_ENDED);
        } else if ("OVERDUE".equals(row.type())) {
            raise(row, step, extras.get());
        } else if ("MISSED".equals(row.type())) {
            escalate(step);
        }
    }

    private void withhold(DeviationRow row, BreachedStep step, Withheld reason) {
        metrics.deviationWithheld(reason);
        log.info("{} not sent, {}: referral {}, step {}", row.type(), reason, step.referralId(), step.actionId());
    }

    /** OVERDUE: a new Sygnal deviation, flagged to the counter-party. */
    private void raise(DeviationRow row, BreachedStep step, StepExtras extras) {
        if (deviations.findByStepInstanceId(step.stepInstanceId()).isPresent()) {
            return;
        }
        Optional<Facts> found = reports.facts(step, extras);
        if (found.isEmpty()) {
            // Cannot happen: a step with a deadline falls due after another step was completed by an event.
            log.error("No hand-off event completed a step of referral {}: OVERDUE {} not sent",
                    step.referralId(), step.actionId());
            return;
        }
        Facts facts = found.get();
        UUID id = UUID.randomUUID();
        ObjectNode report = reports.report(id, facts, ReporterStatus.OPEN.name(), row.detectedAt().toInstant());
        deviations.save(SygnalDeviation.builder()
                .id(id)
                .participantId(facts.participantId())
                .counterpartyId(facts.counterpartyId())
                .referralId(facts.referralId())
                .stepInstanceId(step.stepInstanceId())
                .deviationType(facts.deviationType())
                .severity(facts.severity())
                .expectedState(facts.expectedState())
                .observedState(facts.observedState())
                .reporterStatus(ReporterStatus.OPEN)
                .report(report)
                .build());
        outbox.queue(id, facts.participantId(), facts.counterpartyId(),
                flags.flag(report, facts.participantId(), facts.counterpartyId(), facts.transactionId()));
        metrics.deviationReported(facts.deviationType(), facts.severity());
        log.info("Deviation {} raised: referral {}, step {}, flag queued to {}", id, step.referralId(),
                step.actionId(), facts.counterpartyId());
    }

    /** MISSED: the same report to Case Management, if the deviation is still open (R-28). */
    private void escalate(BreachedStep step) {
        Optional<SygnalDeviation> open = deviations.findByStepInstanceId(step.stepInstanceId())
                .filter(d -> d.getReporterStatus() == ReporterStatus.OPEN);
        if (open.isEmpty()) {
            // Already closed, or none was raised.
            return;
        }
        SygnalDeviation deviation = open.get();
        String transactionId = reports.transactionId(step).orElse(null);
        deviation.setEscalatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        outbox.queue(deviation.getId(), deviation.getParticipantId(), caseManagement,
                flags.flag(deviation.getReport(), deviation.getParticipantId(), caseManagement, transactionId));
        metrics.deviationEscalated();
        log.info("Deviation {} escalated to {}: referral {}, step {}", deviation.getId(), caseManagement,
                step.referralId(), step.actionId());
    }
}
