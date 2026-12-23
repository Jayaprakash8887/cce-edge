package org.openphc.cce.edge.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.support.HandoffEvents;
import org.openphc.cce.edge.support.TrackingIT;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A skipped stage and repeated reports, in the demonstration plan (AT-6, AT-7; plan-definition.md
 * section 6.3, L-9).
 */
class SkippedAndRepeatedIT extends TrackingIT {

    @Autowired
    private MeterRegistry meters;

    private UUID plan;

    @BeforeEach
    void postPlan() throws Exception {
        plan = post("referral-routine-demo");
    }

    /**
     * AT-6: no acceptance message; the first status after {@code on_confirm} is {@code ATTENDED}. It
     * completes {@code accepted} and {@code attended} at its own time, both on time. Both depend on
     * {@code placed} only, so neither is an order violation.
     */
    @Test
    void skippedAcceptance() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        HandoffEvents.Event attended = r.answer("on_status").state("ATTENDED").at(4);
        deliver(r.confirm(), r.answer("on_confirm").at(1), attended);
        sla.judgeDue();

        Instant at = attended.observedAt().toInstant();
        for (String step : new String[] {"accepted", "attended"}) {
            assertThat(steps(r, plan, step)).as(step).singleElement().satisfies(instance -> {
                assertThat(instance.status()).isEqualTo("COMPLETED");
                assertThat(instance.completed()).isEqualTo(at);
                assertThat(instance.sla()).isEqualTo("MET");
            });
        }
        assertThat(deviations(r, plan)).isEmpty();
    }

    /**
     * AT-7: the same event handed over twice is recorded once and counted as a duplicate. A stage
     * reported twice, with different message ids, completes another instance of its steps (L-9); it
     * starts no deadline and raises no deviation.
     */
    @Test
    void repeats() {
        HandoffEvents r = HandoffEvents.referral("ROUTINE", 6);
        HandoffEvents.Event onConfirm = r.answer("on_confirm").at(1);
        deliver(r.confirm(), onConfirm);
        double duplicates = duplicates();

        deliver(onConfirm);

        assertThat(eventLog(onConfirm)).containsExactly("MATCHED");
        assertThat(duplicates()).isEqualTo(duplicates + 1);
        Instant attendedDue = steps(r, plan, "attended").getFirst().due();

        deliver(r.answer("on_status").state("BOOKING_CONFIRMED").at(3),
                r.answer("on_status").state("BOOKING_CONFIRMED").at(4));
        sla.judgeDue();

        // on_confirm and the two reports each completed an instance of received; the two reports, two of accepted.
        assertThat(steps(r, plan, "received")).hasSize(3).allSatisfy(step -> {
            assertThat(step.status()).isEqualTo("COMPLETED");
            assertThat(step.sla()).isEqualTo("MET");
        });
        assertThat(steps(r, plan, "accepted")).hasSize(2).allSatisfy(step -> {
            assertThat(step.status()).isEqualTo("COMPLETED");
            assertThat(step.sla()).isEqualTo("MET");
        });
        assertThat(steps(r, plan, "attended")).singleElement()
                .satisfies(attended -> assertThat(attended.due()).isEqualTo(attendedDue));
        assertThat(deviations(r, plan)).isEmpty();
    }

    /** The matcher's count of events it skipped because it had already recorded them. */
    private double duplicates() {
        return meters.get("cce.events.duplicate").counter().count();
    }
}
