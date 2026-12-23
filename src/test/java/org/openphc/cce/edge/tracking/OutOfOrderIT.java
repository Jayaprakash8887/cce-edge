package org.openphc.cce.edge.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.support.HandoffEvents;
import org.openphc.cce.edge.support.TrackingIT;

/**
 * Events that reach the edge out of order (L-13), and a report for a referral whose {@code confirm} the
 * edge never saw (L-2), in the demonstration plan (plan-definition.md section 6.3).
 */
class OutOfOrderIT extends TrackingIT {

    private UUID plan;

    @BeforeEach
    void postPlan() throws Exception {
        plan = post("referral-routine-demo");
    }

    /**
     * L-13: the answer arrives first. It enrols the referral, completes its step and creates
     * {@code placed}. The {@code confirm} then completes {@code placed}, and the other deadlines are
     * created from placement; the answer's step keeps its one instance.
     */
    @Test
    void anAnswerBeforeItsConfirm() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        HandoffEvents.Event onConfirm = r.answer("on_confirm").at(1);
        deliver(onConfirm);
        deliver(r.confirm());
        sla.judgeDue();

        assertThat(enrolments(r, plan)).containsExactly("ACTIVE");
        assertThat(steps(r, plan, "placed")).singleElement().satisfies(placed -> {
            assertThat(placed.status()).isEqualTo("COMPLETED");
            assertThat(placed.completed()).isEqualTo(r.placedAt().toInstant());
            assertThat(placed.sla()).isEqualTo("MET");
        });
        assertThat(steps(r, plan, "received")).singleElement().satisfies(received -> {
            assertThat(received.completed()).isEqualTo(onConfirm.observedAt().toInstant());
            assertThat(received.sla()).isEqualTo("MET");
        });
        assertThat(steps(r, plan, "accepted")).extracting(Step::due).containsExactly(afterPlacement(r, 5));
        assertThat(steps(r, plan, "attended")).extracting(Step::due).containsExactly(afterPlacement(r, 15));
        assertThat(steps(r, plan, "completed")).extracting(Step::due).containsExactly(afterPlacement(r, 25));
        // Five minutes after placement, accepted is overdue as usual.
        assertThat(deviations(r, plan)).containsExactly("accepted OVERDUE");
    }

    /**
     * L-13: when the SLA evaluator runs between the answer and the {@code confirm}, {@code placed} is
     * judged {@code OVERDUE} before the {@code confirm} completes it, and stays so.
     */
    @Test
    void anAnswerBeforeItsConfirmWithAJudgementBetween() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        deliver(r.answer("on_confirm").at(1));
        sla.judgeDue();
        deliver(r.confirm());
        sla.judgeDue();

        assertThat(steps(r, plan, "placed")).singleElement().satisfies(placed -> {
            assertThat(placed.status()).isEqualTo("COMPLETED");
            assertThat(placed.sla()).isEqualTo("OVERDUE");
        });
        assertThat(steps(r, plan, "accepted")).extracting(Step::due).containsExactly(afterPlacement(r, 5));
        assertThat(deviations(r, plan)).containsExactly("accepted OVERDUE", "placed OVERDUE");
    }

    /**
     * L-2: no {@code confirm} at all. The report enrols the referral and completes its steps; {@code
     * placed} is created due at once and goes {@code OVERDUE}. No other deadline is created, since every
     * deadline counts from {@code placed}. The report completes {@code received}, which creates {@code
     * placed}, and then {@code accepted}, whose prerequisite {@code placed} is still open: an order
     * violation, recorded and not sent (D-13).
     */
    @Test
    void aReportWithoutAConfirm() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        HandoffEvents.Event report = r.answer("on_status").state("BOOKING_CONFIRMED").at(2);
        deliver(report);
        sla.judgeDue();

        assertThat(enrolments(r, plan)).containsExactly("ACTIVE");
        assertThat(completedStepIds(r, plan)).containsExactlyInAnyOrder("received", "accepted");
        assertThat(steps(r, plan, "placed")).singleElement().satisfies(placed -> {
            assertThat(placed.status()).isEqualTo("NOT_STARTED");
            assertThat(placed.due()).isBeforeOrEqualTo(Instant.now());
            assertThat(placed.sla()).isEqualTo("OVERDUE");
        });
        assertThat(stepIds(r, plan)).containsExactlyInAnyOrder("placed", "received", "accepted");
        assertThat(deviations(r, plan)).containsExactly("accepted ORDER_VIOLATION", "placed OVERDUE");
    }
}
