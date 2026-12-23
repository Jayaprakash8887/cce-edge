package org.openphc.cce.edge.sygnal.report;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openphc.cce.common.enums.StepStatus;
import org.openphc.cce.edge.plan.PlanStepExtras;
import org.openphc.cce.edge.plan.StepExtras;
import org.springframework.stereotype.Component;

/**
 * Reads a referral from the tables the matcher fills, for the deviation notifier (sygnal-exchange.md
 * sections 2.1 to 2.3): a breached step, whether its referral has ended, and the completed steps with
 * the hand-off events that completed them. The queries are in {@link ReferralStepRepository}; the
 * plan's extras come from {@link PlanStepExtras}.
 */
@Component
public class ReferralReader {

    private final ReferralStepRepository steps;
    private final PlanStepExtras plans;

    public ReferralReader(ReferralStepRepository steps, PlanStepExtras plans) {
        this.steps = steps;
        this.plans = plans;
    }

    public Optional<BreachedStep> step(UUID stepInstanceId) {
        return steps.findBreachedStep(stepInstanceId);
    }

    /**
     * What the plan says about the step that the matcher does not store: its state, deviation type,
     * severity, whether it is terminal and whether it has a deadline (plan-definition.md section 5).
     * Empty when the plan has no step of that id.
     */
    public Optional<StepExtras> extras(BreachedStep step) {
        return plans.of(step.protocolDefinitionId(), step.actionId());
    }

    /** The referral has ended: one of its terminal steps ({@code cce-edge-terminal}) is completed (L-8). */
    public boolean hasEnded(BreachedStep step) {
        Set<String> terminal = plans.steps(step.protocolDefinitionId()).entrySet().stream()
                .filter(e -> e.getValue().terminal())
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        return !terminal.isEmpty()
                && steps.countSteps(step.protocolInstanceId(), StepStatus.COMPLETED, terminal) > 0;
    }

    /** The referral's completed step instances, first completed first. */
    public List<CompletedStep> completed(BreachedStep step) {
        return steps.findWithEvents(step.protocolInstanceId(), StepStatus.COMPLETED);
    }
}
