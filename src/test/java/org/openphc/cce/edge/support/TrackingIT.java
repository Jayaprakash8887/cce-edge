package org.openphc.cce.edge.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.openphc.cce.edge.converter.delivery.MatcherDelivery;
import org.openphc.cce.edge.converter.export.ExportHandler.Outcome;
import org.openphc.cce.matcher.service.ProtocolDefinitionService;
import org.openphc.cce.sla.service.SlaTransitionEvaluator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Base class of the tracking tests (plan-definition.md section 6): the example plans posted through the
 * protocol service, a referral's hand-off events handed to the matcher as the converter hands them,
 * the SLA evaluator run, and the matcher's and the evaluator's rows read back.
 *
 * <p>Every plan a test posts is a copy under a url of its own, retired after the test, so that no
 * other test's events match it (see {@link Plans}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class TrackingIT extends PostgresIT {

    @LocalServerPort
    private int port;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    private ProtocolDefinitionService matcherProtocols;

    @Autowired
    private MatcherDelivery delivery;

    @Autowired
    private SlaTransitionEvaluator evaluator;

    protected Plans plans;
    protected SlaRunner sla;
    private final List<UUID> posted = new ArrayList<>();

    @BeforeEach
    void tracking() {
        plans = new Plans(port, matcherProtocols);
        sla = new SlaRunner(evaluator);
    }

    @AfterEach
    void retirePlans() throws Exception {
        for (UUID id : posted) {
            plans.retire(id);
        }
    }

    /** Posts a copy of an example plan, retired after the test. */
    protected UUID post(String name) throws Exception {
        return remember(plans.postCopy(name));
    }

    /** Remembers a plan the test posted itself, to retire it after the test. */
    protected UUID remember(UUID plan) {
        posted.add(plan);
        return plan;
    }

    /** Hands the events to the matcher as one export, in order, as the converter does (CR-13). */
    protected void deliver(HandoffEvents.Event... events) {
        assertThat(delivery.deliver(Arrays.stream(events).map(HandoffEvents.Event::toCloudEvent).toList()))
                .isEqualTo(Outcome.ACCEPTED);
    }

    /** A step instance of a referral in one plan. */
    public record Step(String action, String status, String sla, Instant due, Instant completed) {
    }

    /** The referral's step instances in the plan, by step and then in the order they were created. */
    protected List<Step> steps(HandoffEvents referral, UUID plan) {
        return jdbc.query("""
                        SELECT s.action_id, s.step_status, s.sla_status, s.due_date, s.completed_at
                        FROM step_instance s JOIN protocol_instance p ON p.id = s.protocol_instance_id
                        WHERE p.patient_id = ? AND p.protocol_definition_id = ?
                        ORDER BY s.action_id, s.created_at, s.id""",
                (row, i) -> new Step(row.getString(1), row.getString(2), row.getString(3),
                        instant(row.getObject(4, OffsetDateTime.class)),
                        instant(row.getObject(5, OffsetDateTime.class))),
                referral.id(), plan);
    }

    /** The instances of one step. */
    protected List<Step> steps(HandoffEvents referral, UUID plan, String action) {
        return steps(referral, plan).stream().filter(step -> step.action().equals(action)).toList();
    }

    /** The ids of the steps that have an instance. */
    protected List<String> stepIds(HandoffEvents referral, UUID plan) {
        return steps(referral, plan).stream().map(Step::action).distinct().toList();
    }

    /** The ids of the steps with a completed instance. */
    protected List<String> completedStepIds(HandoffEvents referral, UUID plan) {
        return steps(referral, plan).stream()
                .filter(step -> "COMPLETED".equals(step.status()))
                .map(Step::action).distinct().toList();
    }

    /** The referral's deviations in the plan, each as its step and type, such as "accepted OVERDUE". */
    protected List<String> deviations(HandoffEvents referral, UUID plan) {
        return jdbc.queryForList("""
                        SELECT s.action_id || ' ' || d.deviation_type
                        FROM deviation d JOIN step_instance s ON s.id = d.step_instance_id
                        JOIN protocol_instance p ON p.id = s.protocol_instance_id
                        WHERE p.patient_id = ? AND p.protocol_definition_id = ?
                        ORDER BY s.action_id, d.deviation_type""",
                String.class, referral.id(), plan);
    }

    /** The status of each of the referral's enrolments in the plan. */
    protected List<String> enrolments(HandoffEvents referral, UUID plan) {
        return jdbc.queryForList(
                "SELECT status FROM protocol_instance WHERE patient_id = ? AND protocol_definition_id = ?",
                String.class, referral.id(), plan);
    }

    /** The plans the referral is enrolled in, of those given. */
    protected List<UUID> enrolledPlans(HandoffEvents referral, UUID... among) {
        return Arrays.stream(among).filter(plan -> !enrolments(referral, plan).isEmpty()).toList();
    }

    /** The {@code processing_status} of each of the event's rows in {@code matcher_event_log}. */
    protected List<String> eventLog(HandoffEvents.Event event) {
        return jdbc.queryForList("SELECT processing_status FROM matcher_event_log WHERE cloudevents_id = ?",
                String.class, event.toCloudEvent().getId());
    }

    /** Placement plus {@code minutes}, as stored. */
    protected static Instant afterPlacement(HandoffEvents referral, double minutes) {
        return referral.placedAt().toInstant().plusMillis((long) (minutes * 60_000));
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }
}
