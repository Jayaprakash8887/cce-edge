package org.openphc.cce.edge.sygnal.report;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openphc.cce.edge.plan.PlanStepExtras;
import org.openphc.cce.edge.plan.StepExtras;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a referral from the tables the matcher fills, for the deviation notifier (sygnal-exchange.md
 * sections 2.1 to 2.3): a breached step, whether its referral has ended, and the completed steps with
 * the hand-off events that completed them.
 */
@Component
public class ReferralReader {

    /** A step instance with a deviation, and the referral it belongs to. */
    public record BreachedStep(UUID stepInstanceId, String actionId, String stepStatus, UUID protocolInstanceId,
                               UUID protocolDefinitionId, String referralId) {

        public boolean isCompleted() {
            return "COMPLETED".equals(stepStatus);
        }
    }

    /**
     * A completed step instance of the referral, and the hand-off event that completed it: the
     * {@code data} of its {@code matcher_event_log} row, or null when it has none.
     */
    public record CompletedStep(String actionId, String requiredBehavior, OffsetDateTime completedAt,
                                JsonNode event) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper mapper;
    private final PlanStepExtras plans;

    public ReferralReader(JdbcClient jdbc, JsonMapper mapper, PlanStepExtras plans) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.plans = plans;
    }

    public Optional<BreachedStep> step(UUID stepInstanceId) {
        return jdbc.sql("""
                        SELECT s.id, s.action_id, s.step_status, s.protocol_instance_id, p.protocol_definition_id,
                               p.patient_id
                          FROM step_instance s JOIN protocol_instance p ON p.id = s.protocol_instance_id
                         WHERE s.id = :id""")
                .param("id", stepInstanceId)
                .query((rs, i) -> new BreachedStep(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getString(6)))
                .optional();
    }

    /** The plan's extras of the step. */
    public Optional<StepExtras> extras(BreachedStep step) {
        return plans.of(step.protocolDefinitionId(), step.actionId());
    }

    /** The referral has ended: one of its terminal steps ({@code cce-edge-terminal}) is completed (L-8). */
    public boolean hasEnded(BreachedStep step) {
        Set<String> terminal = plans.steps(step.protocolDefinitionId()).entrySet().stream()
                .filter(e -> e.getValue().terminal())
                .map(java.util.Map.Entry::getKey)
                .collect(Collectors.toSet());
        if (terminal.isEmpty()) {
            return false;
        }
        return jdbc.sql("""
                        SELECT count(*) FROM step_instance
                         WHERE protocol_instance_id = :enrolment AND step_status = 'COMPLETED'
                           AND action_id IN (:terminal)""")
                .param("enrolment", step.protocolInstanceId())
                .param("terminal", terminal)
                .query(Long.class).single() > 0;
    }

    /** The referral's completed step instances, first completed first. */
    public List<CompletedStep> completed(BreachedStep step) {
        return jdbc.sql("""
                        SELECT s.action_id, s.required_behavior, s.completed_at, e.data::text
                          FROM step_instance s LEFT JOIN matcher_event_log e ON e.id = s.matched_event_id
                         WHERE s.protocol_instance_id = :enrolment AND s.step_status = 'COMPLETED'
                         ORDER BY s.completed_at, s.repeat_index, s.created_at""")
                .param("enrolment", step.protocolInstanceId())
                .query((rs, i) -> {
                    String data = rs.getString(4);
                    return new CompletedStep(rs.getString(1), rs.getString(2),
                            rs.getObject(3, OffsetDateTime.class), data == null ? null : mapper.readTree(data));
                })
                .list();
    }
}
