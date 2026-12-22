package org.openphc.cce.edge.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.support.HandoffEvents;
import org.openphc.cce.edge.support.TrackingIT;

/**
 * A referral through the demonstration plan, as AT-1 to AT-5 describe it at the seeker's edge: what the
 * matcher records and what the SLA evaluator judges (plan-definition.md sections 6.1 to 6.3). The
 * Sygnal part of those scenarios, flags and their answers, is tested with the notifier.
 *
 * <p>Deadlines of the demonstration plan, from placement: {@code received} 2 minutes, {@code accepted}
 * 5, {@code attended} 15, {@code completed} 25.
 */
class ReferralLifecycleIT extends TrackingIT {

    private UUID plan;

    @BeforeEach
    void postPlan() throws Exception {
        plan = post("referral-routine-demo");
    }

    /**
     * AT-1: every step on time. Each later report completes the earlier steps again, each in an instance
     * of its own (L-9), and the enrolment stays active after {@code completed} (L-8).
     */
    @Test
    void onTime() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 30);
        deliver(r.confirm(),
                r.answer("on_confirm").at(1),
                r.answer("on_status").state("BOOKING_CONFIRMED").at(4),
                r.answer("on_status").state("ATTENDED").at(14),
                r.answer("on_status").state("CLOSED").at(24));
        sla.judgeDue();

        assertThat(enrolments(r, plan)).containsExactly("ACTIVE");
        assertThat(steps(r, plan)).extracting(Step::action).containsExactly(
                "accepted", "accepted", "accepted",
                "attended", "attended",
                "completed",
                "placed",
                "received", "received", "received", "received");
        assertThat(steps(r, plan)).allSatisfy(step -> {
            assertThat(step.status()).as(step.action()).isEqualTo("COMPLETED");
            assertThat(step.sla()).as(step.action()).isEqualTo("MET");
        });
        assertThat(deviations(r, plan)).isEmpty();
    }

    /** AT-2: received, never accepted. Five minutes after placement, {@code accepted} is overdue. */
    @Test
    void notAccepted() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();

        assertThat(steps(r, plan, "placed")).extracting(Step::sla).containsExactly("MET");
        assertThat(steps(r, plan, "received")).extracting(Step::sla).containsExactly("MET");
        assertThat(steps(r, plan, "accepted")).singleElement().satisfies(accepted -> {
            assertThat(accepted.status()).isEqualTo("NOT_STARTED");
            assertThat(accepted.sla()).isEqualTo("OVERDUE");
            assertThat(accepted.due()).isEqualTo(afterPlacement(r, 5));
        });
        // attended and completed are not due yet.
        assertThat(steps(r, plan, "attended")).extracting(Step::sla).containsOnlyNulls();
        assertThat(steps(r, plan, "completed")).extracting(Step::sla).containsOnlyNulls();
        assertThat(deviations(r, plan)).containsExactly("accepted OVERDUE");
    }

    /**
     * AT-3: after AT-2, a late acceptance. {@code accepted} is completed and stays {@code OVERDUE};
     * {@code attended} keeps its deadline from placement.
     */
    @Test
    void lateAcceptance() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        deliver(r.confirm(), r.answer("on_confirm").at(1));
        sla.judgeDue();
        Instant attendedDue = steps(r, plan, "attended").getFirst().due();

        HandoffEvents.Event acceptance = r.answer("on_status").state("BOOKING_CONFIRMED").at(6);
        deliver(acceptance);
        sla.judgeDue();

        assertThat(steps(r, plan, "accepted")).singleElement().satisfies(accepted -> {
            assertThat(accepted.status()).isEqualTo("COMPLETED");
            assertThat(accepted.completed()).isEqualTo(acceptance.observedAt().toInstant());
            assertThat(accepted.sla()).isEqualTo("OVERDUE");
        });
        assertThat(steps(r, plan, "attended")).singleElement().satisfies(attended -> {
            assertThat(attended.due()).isEqualTo(attendedDue).isEqualTo(afterPlacement(r, 15));
            assertThat(attended.sla()).isNull();
        });
        assertThat(deviations(r, plan)).containsExactly("accepted OVERDUE");
    }

    /**
     * AT-4: the {@code confirm} got no answer ({@code NO_RESPONSE}). The referral is still enrolled, and
     * two minutes after placement {@code received} is overdue.
     */
    @Test
    void notReceived() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 3);
        deliver(r.confirm().outcome("NO_RESPONSE"));
        sla.judgeDue();

        assertThat(enrolments(r, plan)).containsExactly("ACTIVE");
        assertThat(steps(r, plan, "placed")).extracting(Step::status, Step::sla).containsExactly(
                tuple("COMPLETED", "MET"));
        assertThat(steps(r, plan, "received")).singleElement().satisfies(received -> {
            assertThat(received.status()).isEqualTo("NOT_STARTED");
            assertThat(received.sla()).isEqualTo("OVERDUE");
            assertThat(received.due()).isEqualTo(afterPlacement(r, 2));
        });
        assertThat(deviations(r, plan)).containsExactly("received OVERDUE");
    }

    /**
     * AT-5: declined at receipt. {@code received} and {@code declined} are completed; the enrolment stays
     * active, so {@code accepted} still goes {@code OVERDUE} and its deviation row is recorded (L-8).
     */
    @Test
    void declinedAtReceipt() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        deliver(r.confirm(), r.answer("on_confirm").state("PROVIDER_CANCELLED").at(1));
        sla.judgeDue();

        assertThat(completedStepIds(r, plan)).containsExactlyInAnyOrder("placed", "received", "declined");
        assertThat(enrolments(r, plan)).containsExactly("ACTIVE");
        // declined is optional, so it is never judged.
        assertThat(steps(r, plan, "declined")).extracting(Step::sla).containsOnlyNulls();
        assertThat(steps(r, plan, "accepted")).extracting(Step::sla).containsExactly("OVERDUE");
        assertThat(deviations(r, plan)).containsExactly("accepted OVERDUE");
    }
}
