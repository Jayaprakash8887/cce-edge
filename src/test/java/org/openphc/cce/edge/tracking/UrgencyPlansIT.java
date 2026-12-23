package org.openphc.cce.edge.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.support.HandoffEvents;
import org.openphc.cce.edge.support.TrackingIT;

/**
 * The pilot's three plans posted together, one per urgency (D-29): a referral is tracked in the plan
 * of its urgency, an answer without one is also recorded in the others (L-16), and the provider side
 * of the same hand-offs matches nothing (AT-11).
 */
class UrgencyPlansIT extends TrackingIT {

    private UUID routine;
    private UUID urgent;
    private UUID emergency;

    @BeforeEach
    void postPlans() throws Exception {
        routine = post("referral-routine");
        urgent = post("referral-urgent");
        emergency = post("referral-emergency");
    }

    /** A referral and its answers, all of one urgency, are tracked in that urgency's plan only. */
    @Test
    void aReferralIsTrackedInThePlanOfItsUrgency() {
        HandoffEvents r = HandoffEvents.referral("URGENT", 10);
        deliver(r.confirm(),
                r.answer("on_confirm").at(1),
                r.answer("on_status").state("BOOKING_CONFIRMED").at(2));

        assertThat(enrolledPlans(r, routine, urgent, emergency)).containsExactly(urgent);
        assertThat(completedStepIds(r, urgent)).containsExactlyInAnyOrder("placed", "received", "accepted");
        // The urgent plan's deadlines: received 1 hour after placement, accepted 1 day.
        assertThat(steps(r, urgent, "attended")).extracting(Step::due)
                .containsExactly(afterPlacement(r, 8 * 24 * 60));
    }

    /** The routine plan also takes a {@code confirm} with no urgency (section 6.1). */
    @Test
    void aConfirmWithoutUrgencyIsRoutine() {
        HandoffEvents r = HandoffEvents.referral(null, 10);
        deliver(r.confirm());

        assertThat(enrolledPlans(r, routine, urgent, emergency)).containsExactly(routine);
    }

    /**
     * L-16: an answer with no urgency also enrols the referral in the other urgencies' plans and
     * completes its step there. In those, {@code placed} is created due at once and goes {@code OVERDUE}.
     */
    @Test
    void anAnswerWithoutUrgencyIsRecordedInEveryPlan() {
        HandoffEvents r = HandoffEvents.referral("URGENT", 10);
        deliver(r.confirm(), r.answer("on_confirm").urgency(null).at(1));
        sla.judgeDue();

        assertThat(enrolledPlans(r, routine, urgent, emergency)).containsExactly(routine, urgent, emergency);
        assertThat(completedStepIds(r, urgent)).containsExactlyInAnyOrder("placed", "received");
        assertThat(deviations(r, urgent)).isEmpty();
        for (UUID other : new UUID[] {routine, emergency}) {
            assertThat(completedStepIds(r, other)).containsExactly("received");
            assertThat(steps(r, other, "placed")).extracting(Step::status, Step::sla)
                    .containsExactly(tuple("NOT_STARTED", "OVERDUE"));
            // Every other deadline counts from placed, which never completes there.
            assertThat(stepIds(r, other)).containsExactlyInAnyOrder("placed", "received");
        }
    }

    /** An urgency no plan names matches nothing. */
    @Test
    void anUnknownUrgencyMatchesNothing() {
        HandoffEvents r = HandoffEvents.referral("STAT", 10);
        HandoffEvents.Event confirm = r.confirm();
        deliver(confirm);

        assertThat(enrolledPlans(r, routine, urgent, emergency)).isEmpty();
        assertThat(eventLog(confirm)).containsExactly("ZERO_MATCH");
    }

    /**
     * AT-11: the provider's installation records the same hand-offs with role {@code PROVIDER}. No step
     * of a seeker plan matches them, nothing is enrolled, and each is logged {@code ZERO_MATCH}.
     */
    @Test
    void theProviderSideMatchesNothing() {
        HandoffEvents r = HandoffEvents.referral("URGENT", 10);
        HandoffEvents.Event[] events = {
                r.confirm().atProvider(),
                r.answer("on_confirm").at(1).atProvider(),
                r.answer("on_status").state("BOOKING_CONFIRMED").at(2).atProvider(),
                r.answer("on_status").state("CLOSED").urgency(null).at(3).atProvider()};
        deliver(events);

        assertThat(enrolledPlans(r, routine, urgent, emergency)).isEmpty();
        for (HandoffEvents.Event event : events) {
            assertThat(eventLog(event)).containsExactly("ZERO_MATCH");
        }
    }
}
