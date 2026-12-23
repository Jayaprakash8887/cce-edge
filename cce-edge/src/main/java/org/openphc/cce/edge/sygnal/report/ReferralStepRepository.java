package org.openphc.cce.edge.sygnal.report;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.common.entity.StepInstance;
import org.openphc.cce.common.enums.StepStatus;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * The deviation notifier's reads of the matcher's step instances (sygnal-exchange.md section 2.3), in
 * JPQL over cce-common-util's entities and the matcher's {@code MatcherEventLog}. Read-only.
 */
@org.springframework.stereotype.Repository
public interface ReferralStepRepository extends Repository<StepInstance, UUID> {

    /** The step, with its enrolment, plan and referral. */
    @Query("""
            SELECT new org.openphc.cce.edge.sygnal.report.BreachedStep(
                       s.id, s.actionId, s.stepStatus, p.id, p.protocolDefinition.id, p.patientId)
              FROM StepInstance s JOIN s.protocolInstance p
             WHERE s.id = :id""")
    Optional<BreachedStep> findBreachedStep(@Param("id") UUID stepInstanceId);

    /** How many of the enrolment's instances of these steps have this status. */
    @Query("""
            SELECT COUNT(s) FROM StepInstance s
             WHERE s.protocolInstance.id = :enrolment AND s.stepStatus = :status AND s.actionId IN :actions""")
    long countSteps(@Param("enrolment") UUID protocolInstanceId, @Param("status") StepStatus status,
                    @Param("actions") Collection<String> actionIds);

    /** The enrolment's instances with this status, first completed first, each with its event's data. */
    @Query("""
            SELECT new org.openphc.cce.edge.sygnal.report.CompletedStep(
                       s.actionId, s.requiredBehavior, s.completedAt, e.data)
              FROM StepInstance s LEFT JOIN MatcherEventLog e ON e.id = s.matchedEventId
             WHERE s.protocolInstance.id = :enrolment AND s.stepStatus = :status
             ORDER BY s.completedAt, s.repeatIndex, s.createdAt""")
    List<CompletedStep> findWithEvents(@Param("enrolment") UUID protocolInstanceId,
                                       @Param("status") StepStatus status);
}
