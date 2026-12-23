package org.openphc.cce.edge.sygnal.report;

import java.util.UUID;
import org.openphc.cce.common.enums.StepStatus;

/**
 * A step instance with a deviation, and the referral it belongs to (sygnal-exchange.md section 2.3).
 *
 * @param protocolInstanceId   the referral's enrolment
 * @param protocolDefinitionId the stored plan, and so the plan version, the enrolment follows
 * @param referralId           {@code protocol_instance.patient_id}: the referral id
 */
public record BreachedStep(UUID stepInstanceId, String actionId, StepStatus stepStatus, UUID protocolInstanceId,
                           UUID protocolDefinitionId, String referralId) {

    public boolean isCompleted() {
        return stepStatus == StepStatus.COMPLETED;
    }
}
