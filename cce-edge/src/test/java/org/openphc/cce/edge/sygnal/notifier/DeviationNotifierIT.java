package org.openphc.cce.edge.sygnal.notifier;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.contracts.SygnalExamplesTest;
import org.openphc.cce.edge.support.HandoffEvents;
import org.openphc.cce.edge.support.TrackingIT;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviationRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The deviation notifier against the matcher and the SLA evaluator, in the demonstration plan
 * (sygnal-exchange.md sections 2.1 and 2.2): each row of the pass 1 table, escalation, the closing rules,
 * and two notifiers on one database (N-5). Flags are queued, not sent: the outbox sender has its own test.
 */
class DeviationNotifierIT extends TrackingIT {

    private static final String SEEKER = HandoffEvents.SEEKER_ID;
    private static final String PROVIDER = HandoffEvents.PROVIDER_ID;
    private static final String CENTRE = "centre.example.org";
    /** Past the grace period of a step due 5 minutes after placement: one day (tolerance-days 1). */
    private static final long A_DAY_AND_MORE = 24 * 60 + 10;

    @Autowired
    DeviationNotifier notifier;
    @Autowired
    SygnalDeviationRepository deviations;
    @Autowired
    JsonMapper json;
    @Autowired
    MeterRegistry meters;

    private UUID plan;

    /** A queued flag: its receiver, its report's status, and the whole message. */
    record Queued(String receiver, String reporterStatus, String status, JsonNode flag) {
    }

    @BeforeEach
    void postPlan() throws Exception {
        plan = post("referral-routine-demo");
    }

    /** AT-2: accepted overdue. A deviation is raised and flagged to the provider (R-18). */
    @Test
    void anOverdueStepIsFlaggedToTheCounterParty() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();
        double reported = reported("SLA_BREACH", "MEDIUM");

        notifier.notifyDue();

        SygnalDeviation deviation = only(r);
        assertThat(deviation.getParticipantId()).isEqualTo(SEEKER);
        assertThat(deviation.getCounterpartyId()).isEqualTo(PROVIDER);
        assertThat(deviation.getDeviationType()).isEqualTo("SLA_BREACH");
        assertThat(deviation.getSeverity()).isEqualTo("MEDIUM");
        assertThat(deviation.getExpectedState()).isEqualTo("ACCEPTED");
        assertThat(deviation.getObservedState()).isEqualTo("PLACED");
        assertThat(deviation.getReporterStatus()).isEqualTo(SygnalDeviation.ReporterStatus.OPEN);
        assertThat(deviation.getEscalatedAt()).isNull();
        assertThat(unreported(r)).isZero();
        assertThat(reported("SLA_BREACH", "MEDIUM")).isEqualTo(reported + 1);

        assertThat(queued(deviation)).singleElement().satisfies(queued -> {
            assertThat(queued.receiver()).isEqualTo(PROVIDER);
            JsonNode flag = queued.flag();
            JsonNode context = flag.path("context");
            assertThat(context.path("action").asString()).isEqualTo("sygnal/deviation/flag");
            assertThat(context.path("networkId").asString()).isEqualTo("test.example.org/test_network_registry");
            assertThat(context.path("senderId").asString()).isEqualTo(SEEKER);
            assertThat(context.path("receiverId").asString()).isEqualTo(PROVIDER);
            assertThat(context.path("transactionId").asString()).isEqualTo(r.transactionId());
            assertThat(context.has("receiverUri")).isFalse();
            assertThat(flag.path("message")).isEqualTo(deviation.getReport());
            assertThat(flag.path("message").path("id").asString()).isEqualTo(deviation.getId().toString());
            assertThat(flag.path("message").path("transitionRef").asString()).isEqualTo(r.id());
            assertThat(Instant.parse(flag.path("message").path("reportedAt").asString()))
                    .isEqualTo(detectedAt(r, "OVERDUE"));
            // With the address the sender sets, a valid Sygnal v0.9 flag.
            ObjectNode addressed = (ObjectNode) flag.deepCopy();
            ((ObjectNode) addressed.path("context")).put("receiverUri", "https://b.example.org/sygnal/receiver");
            assertThat(SygnalExamplesTest.requestSchema("sygnal/deviation/flag").validate(addressed)).isEmpty();
        });
    }

    /** AT-4: received overdue. The report has no expectedState: received reports none. */
    @Test
    void aStepWithNoStateIsFlaggedWithoutAnExpectedState() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 3);
        deliver(r.confirm().outcome("NO_RESPONSE"));
        sla.judgeDue();

        notifier.notifyDue();

        SygnalDeviation deviation = only(r);
        assertThat(deviation.getDeviationType()).isEqualTo("NOT_RECEIVED");
        assertThat(deviation.getExpectedState()).isNull();
        assertThat(deviation.getReport().has("expectedState")).isFalse();
        assertThat(deviation.getReport().path("observedState").path("code").asString()).isEqualTo("PLACED");
    }

    /** AT-3: the late acceptance closes the deviation, and the closing goes to the provider (R-20). */
    @Test
    void aLateCompletionClosesTheDeviation() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 7);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();
        notifier.notifyDue();

        deliver(r.answer("on_status").state("BOOKING_CONFIRMED").at(6));
        DeviationNotifier.Run run = notifier.notifyDue();

        assertThat(run.closed()).isPositive();
        SygnalDeviation deviation = only(r);
        assertThat(deviation.getReporterStatus()).isEqualTo(SygnalDeviation.ReporterStatus.CLOSED);
        assertThat(deviation.getReport().path("reporterStatus").asString()).isEqualTo("CLOSED");
        List<Queued> queued = queued(deviation);
        assertThat(queued).extracting(Queued::receiver, Queued::reporterStatus)
                .containsExactly(tuple(PROVIDER, "OPEN"), tuple(PROVIDER, "CLOSED"));
        // The same report, with the same id; only its status changed.
        ObjectNode open = (ObjectNode) queued.get(0).flag().path("message").deepCopy();
        open.put("reporterStatus", "CLOSED");
        assertThat(queued.get(1).flag().path("message")).isEqualTo(open);
        assertThat(queued.get(1).flag().path("context").path("messageId"))
                .isNotEqualTo(queued.get(0).flag().path("context").path("messageId"));

        // Closed once.
        assertThat(notifier.notifyDue().closed()).isZero();
        assertThat(queued(deviation)).hasSize(2);
    }

    /** A referral that ends closes its open deviations (R-16): here the seeker cancels it. */
    @Test
    void anEndedReferralClosesItsDeviations() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 8);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();
        notifier.notifyDue();

        deliver(r.cancel().at(7));
        notifier.notifyDue();

        SygnalDeviation deviation = only(r);
        assertThat(deviation.getReporterStatus()).isEqualTo(SygnalDeviation.ReporterStatus.CLOSED);
        assertThat(queued(deviation)).extracting(Queued::reporterStatus).containsExactly("OPEN", "CLOSED");
    }

    /** AT-5: declined at receipt. accepted still goes OVERDUE, but the referral has ended: nothing is sent. */
    @Test
    void nothingIsSentForAnEndedReferral() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        deliver(r.confirm(), r.answer("on_confirm").state("PROVIDER_CANCELLED").at(1));
        sla.judgeDue();
        double withheld = withheld("REFERRAL_ENDED");

        notifier.notifyDue();

        assertThat(deviations(r, plan)).containsExactly("accepted OVERDUE");
        assertThat(raised(r)).isEmpty();
        assertThat(unreported(r)).isZero();
        assertThat(withheld("REFERRAL_ENDED")).isEqualTo(withheld + 1);
    }

    /**
     * L-2: a report with no confirm. placed, created without its event, goes OVERDUE but has no deadline;
     * the order violation is recorded, not sent (D-13).
     */
    @Test
    void nothingIsSentForAStepWithNoDeadlineOrAnOrderViolation() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        deliver(r.answer("on_status").state("BOOKING_CONFIRMED").at(2));
        sla.judgeDue();
        double withheld = withheld("NO_DEADLINE");

        notifier.notifyDue();

        assertThat(deviations(r, plan)).containsExactly("accepted ORDER_VIOLATION", "placed OVERDUE");
        assertThat(raised(r)).isEmpty();
        assertThat(unreported(r)).isZero();
        assertThat(withheld("NO_DEADLINE")).isEqualTo(withheld + 1);
    }

    /**
     * A step past its grace period: OVERDUE and MISSED in one sweep. The deviation is raised and then
     * escalated to Case Management with the same report (R-28).
     */
    @Test
    void aMissedStepIsEscalatedToCaseManagement() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", A_DAY_AND_MORE);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();
        assertThat(deviations(r, plan)).contains("accepted MISSED", "accepted OVERDUE");
        double escalated = meters.get("cce.edge.deviations.escalated").counter().count();

        notifier.notifyDue();

        SygnalDeviation accepted = raised(r, "accepted");
        assertThat(accepted.getEscalatedAt()).isNotNull();
        List<Queued> queued = queued(accepted);
        assertThat(queued).extracting(Queued::receiver).containsExactly(PROVIDER, CENTRE);
        assertThat(queued.get(1).flag().path("message")).isEqualTo(queued.get(0).flag().path("message"));
        assertThat(queued.get(1).flag().path("context").path("receiverId").asString()).isEqualTo(CENTRE);
        assertThat(queued.get(1).flag().path("context").path("transactionId").asString()).isEqualTo(r.transactionId());
        assertThat(meters.get("cce.edge.deviations.escalated").counter().count()).isEqualTo(escalated + 1);
        // attended and completed are overdue too, but not yet missed.
        assertThat(raised(r)).extracting(SygnalDeviation::getEscalatedAt).filteredOn(at -> at != null).hasSize(1);
    }

    /**
     * Escalated even when the flag to the provider failed; and then the closing goes to Case Management
     * only, since the provider never had the deviation (section 2.2).
     */
    @Test
    void aClosingGoesOnlyWhereTheFirstFlagDidNotFail() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", A_DAY_AND_MORE);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();
        notifier.notifyDue();
        SygnalDeviation accepted = raised(r, "accepted");
        jdbc.update("UPDATE sygnal_outbox SET status = 'FAILED', failure_reason = 'NOT_REGISTERED'"
                + " WHERE sygnal_deviation_id = ? AND receiver_id = ?", accepted.getId(), PROVIDER);

        deliver(r.answer("on_status").state("BOOKING_CONFIRMED").at(A_DAY_AND_MORE - 1));
        notifier.notifyDue();

        assertThat(deviations.findById(accepted.getId()).orElseThrow().getReporterStatus())
                .isEqualTo(SygnalDeviation.ReporterStatus.CLOSED);
        assertThat(queued(accepted)).extracting(Queued::receiver, Queued::reporterStatus).containsExactly(
                tuple(PROVIDER, "OPEN"), tuple(CENTRE, "OPEN"), tuple(CENTRE, "CLOSED"));
    }

    /** A MISSED row for a deviation already closed sends nothing. */
    @Test
    void aMissedStepWhoseDeviationIsClosedIsNotEscalated() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 7);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();
        notifier.notifyDue();
        deliver(r.answer("on_status").state("BOOKING_CONFIRMED").at(6));
        notifier.notifyDue();
        SygnalDeviation accepted = raised(r, "accepted");
        UUID step = accepted.getStepInstanceId();
        jdbc.update("INSERT INTO deviation (id, step_instance_id, deviation_type) VALUES (?, ?, 'MISSED')",
                UUID.randomUUID(), step);

        notifier.notifyDue();

        assertThat(deviations.findById(accepted.getId()).orElseThrow().getEscalatedAt()).isNull();
        assertThat(queued(accepted)).extracting(Queued::receiver).containsOnly(PROVIDER);
        assertThat(unreported(r)).isZero();
    }

    /** N-5: two edges on one database. Each breach raises one deviation and queues one flag. */
    @Test
    void twoNotifiersOnOneDatabaseRaiseEachDeviationOnce(@Autowired NewDeviationRowHandler newRows,
                                                         @Autowired ClosingPass closing,
                                                         @Autowired PlatformTransactionManager transactions,
                                                         @Autowired EdgeProperties props) throws Exception {
        List<HandoffEvents> referrals = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
            deliver(r.confirm(), r.answer("on_confirm").at(1));
            referrals.add(r);
        }
        sla.judgeDue();
        DeviationNotifier other = new DeviationNotifier(newRows, closing, deviations, transactions, props);

        CountDownLatch start = new CountDownLatch(1);
        CompletableFuture<DeviationNotifier.Run> first = CompletableFuture.supplyAsync(() -> after(start, notifier));
        CompletableFuture<DeviationNotifier.Run> second = CompletableFuture.supplyAsync(() -> after(start, other));
        start.countDown();
        first.get();
        second.get();

        for (HandoffEvents r : referrals) {
            assertThat(raised(r)).singleElement().satisfies(d -> assertThat(queued(d)).hasSize(1));
            assertThat(unreported(r)).isZero();
        }
    }

    // ---- helpers ----

    private static DeviationNotifier.Run after(CountDownLatch start, DeviationNotifier notifier) {
        try {
            start.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return notifier.notifyDue();
    }

    private static org.assertj.core.groups.Tuple tuple(Object... values) {
        return org.assertj.core.groups.Tuple.tuple(values);
    }

    /** The referral's Sygnal deviations. */
    private List<SygnalDeviation> raised(HandoffEvents referral) {
        return jdbc.queryForList("SELECT id FROM sygnal_deviation WHERE referral_id = ? ORDER BY created_at",
                        UUID.class, referral.id()).stream()
                .map(id -> deviations.findById(id).orElseThrow())
                .toList();
    }

    /** The referral's Sygnal deviation of one step. */
    private SygnalDeviation raised(HandoffEvents referral, String step) {
        UUID id = jdbc.queryForObject("""
                        SELECT d.id FROM sygnal_deviation d JOIN step_instance s ON s.id = d.step_instance_id
                         WHERE d.referral_id = ? AND s.action_id = ?""", UUID.class, referral.id(), step);
        return deviations.findById(id).orElseThrow();
    }

    private SygnalDeviation only(HandoffEvents referral) {
        List<SygnalDeviation> raised = raised(referral);
        assertThat(raised).hasSize(1);
        return raised.getFirst();
    }

    /** The flags queued for the deviation, in the order they were queued. */
    private List<Queued> queued(SygnalDeviation deviation) {
        return jdbc.query("""
                        SELECT receiver_id, status, payload::text FROM sygnal_outbox
                         WHERE sygnal_deviation_id = ? ORDER BY created_at, id""",
                (row, i) -> {
                    JsonNode flag = json.readTree(row.getString(3));
                    return new Queued(row.getString(1), flag.path("message").path("reporterStatus").asString(),
                            row.getString(2), flag);
                },
                deviation.getId());
    }

    /** The referral's deviation rows the notifier has not handled. */
    private long unreported(HandoffEvents referral) {
        return jdbc.queryForObject("""
                        SELECT count(*) FROM deviation d JOIN step_instance s ON s.id = d.step_instance_id
                        JOIN protocol_instance p ON p.id = s.protocol_instance_id
                        WHERE p.patient_id = ? AND d.reported_at IS NULL""", Long.class, referral.id());
    }

    private Instant detectedAt(HandoffEvents referral, String type) {
        return jdbc.queryForObject("""
                        SELECT d.detected_at FROM deviation d JOIN step_instance s ON s.id = d.step_instance_id
                        JOIN protocol_instance p ON p.id = s.protocol_instance_id
                        WHERE p.patient_id = ? AND d.deviation_type = ?""",
                OffsetDateTime.class, referral.id(), type).toInstant();
    }

    private double reported(String type, String severity) {
        var counter = meters.find("cce.edge.deviations.reported").tag("type", type).tag("severity", severity).counter();
        return counter == null ? 0 : counter.count();
    }

    private double withheld(String reason) {
        return meters.get("cce.edge.deviations.withheld").tag("reason", reason).counter().count();
    }
}
