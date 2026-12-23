package org.openphc.cce.edge.sygnal.notifier;

import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviationRepository;
import org.openphc.cce.edge.sygnal.outbox.OutboxRepository;
import org.openphc.cce.edge.sygnal.report.DeviationReportBuilder;
import org.openphc.cce.edge.sygnal.report.FlagMessageFactory;
import org.openphc.cce.edge.sygnal.report.ReferralReader;
import org.openphc.cce.edge.sygnal.report.ReferralReader.BreachedStep;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * Pass 2 of the deviation notifier (sygnal-exchange.md section 2.2): closes an open deviation whose step
 * is now completed, or whose referral has ended, and queues the report again with the same {@code id}
 * and {@code reporterStatus} {@code CLOSED} (D-12, R-16, R-20). The caller gives the transaction.
 */
@Component
public class ClosingPass {

    private static final Logger log = LoggerFactory.getLogger(ClosingPass.class);

    private final SygnalDeviationRepository deviations;
    private final ReferralReader referrals;
    private final DeviationReportBuilder reports;
    private final FlagMessageFactory flags;
    private final OutboxRepository outbox;
    private final String caseManagement;

    public ClosingPass(SygnalDeviationRepository deviations, ReferralReader referrals, DeviationReportBuilder reports,
                       FlagMessageFactory flags, OutboxRepository outbox, EdgeProperties props) {
        this.deviations = deviations;
        this.referrals = referrals;
        this.reports = reports;
        this.flags = flags;
        this.outbox = outbox;
        this.caseManagement = props.caseManagement().participantId();
    }

    /**
     * In the caller's transaction: closes the deviation if it is still open, nobody else holds it, and
     * its step is completed or its referral has ended. True when it was closed.
     */
    public boolean closeIfDone(UUID deviationId) {
        Optional<SygnalDeviation> open = deviations.lockIfOpen(deviationId);
        if (open.isEmpty()) {
            return false;
        }
        SygnalDeviation deviation = open.get();
        BreachedStep step = referrals.step(deviation.stepInstanceId())
                .orElseThrow(() -> new IllegalStateException("No step_instance " + deviation.stepInstanceId()));
        boolean completed = step.isCompleted();
        if (!completed && !referrals.hasEnded(step)) {
            return false;
        }
        ObjectNode report = (ObjectNode) deviation.report().deepCopy();
        report.put("reporterStatus", SygnalDeviation.CLOSED);
        deviations.closed(deviation.id(), report);

        String transactionId = reports.transactionId(step).orElse(null);
        // A receiver whose first flag failed never had the deviation: it gets no closing either.
        if (!outbox.firstFlagFailed(deviation.id(), deviation.counterpartyId())) {
            outbox.queue(deviation.id(), deviation.participantId(), deviation.counterpartyId(),
                    flags.flag(report, deviation.participantId(), deviation.counterpartyId(), transactionId));
        }
        if (deviation.escalatedAt() != null && !outbox.firstFlagFailed(deviation.id(), caseManagement)) {
            outbox.queue(deviation.id(), deviation.participantId(), caseManagement,
                    flags.flag(report, deviation.participantId(), caseManagement, transactionId));
        }
        log.info("Deviation {} closed, {}: referral {}, step {}", deviation.id(),
                completed ? "step completed" : "referral ended", step.referralId(), step.actionId());
        return true;
    }
}
