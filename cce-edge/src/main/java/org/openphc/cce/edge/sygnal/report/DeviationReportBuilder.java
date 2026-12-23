package org.openphc.cce.edge.sygnal.report;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.edge.plan.PlanStepExtras;
import org.openphc.cce.edge.plan.StepExtras;
import org.openphc.cce.edge.sygnal.report.ReferralReader.BreachedStep;
import org.openphc.cce.edge.sygnal.report.ReferralReader.CompletedStep;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The values of a raised deviation (sygnal-exchange.md section 2.3), and its Sygnal
 * {@code DeviationReport} (section 2.4). The report holds only these fields (R-27): no
 * {@code deviationAttributes}, nothing about the patient.
 */
@Component
public class DeviationReportBuilder {

    static final String SYGNAL_CONTEXT = "https://spec.sygnal.network/contexts/v0.9.jsonld";
    static final String CODED_VALUES_CONTEXT =
            "https://raw.githubusercontent.com/Medtronic-LABS/sygnal/main/codedvalues/context.jsonld";

    /**
     * What a report says, besides its id, status and time.
     *
     * @param participantId  the served participant, the reporter
     * @param counterpartyId the provider: its Beckn subscriber id is its Sygnal id (D-24)
     * @param transactionId  the referral's Beckn {@code transactionId}, the flags' {@code transactionId}
     * @param expectedState  the breached step's state, or null when it has none
     * @param observedState  the state of the furthest completed step that has one, or null
     * @param evidenceHash   the {@code evidenceHash} of the event that first completed that step, or null
     */
    public record Facts(String referralId, String participantId, String counterpartyId, String transactionId,
                        String deviationType, String severity, String expectedState, String observedState,
                        JsonNode evidenceHash) {
    }

    private final ReferralReader referrals;
    private final PlanStepExtras plans;
    private final JsonMapper mapper;

    public DeviationReportBuilder(ReferralReader referrals, PlanStepExtras plans, JsonMapper mapper) {
        this.referrals = referrals;
        this.plans = plans;
        this.mapper = mapper;
    }

    /**
     * The facts of a deviation of the step, from the referral's tables. Empty when no completed step
     * of the referral has a hand-off event, so that there is no counter-party to name.
     */
    public Optional<Facts> facts(BreachedStep step, StepExtras breached) {
        Map<String, StepExtras> steps = plans.steps(step.protocolDefinitionId());
        return facts(step.referralId(), breached, steps, referrals.completed(step));
    }

    /** The referral's Beckn {@code transactionId}, for a later flag about one of its deviations. */
    public Optional<String> transactionId(BreachedStep step) {
        return entryEvent(plans.steps(step.protocolDefinitionId()), referrals.completed(step))
                .map(event -> event.path("transactionId").asString(null));
    }

    static Optional<Facts> facts(String referralId, StepExtras breached, Map<String, StepExtras> steps,
                                 List<CompletedStep> completed) {
        Optional<JsonNode> source = entryEvent(steps, completed);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        JsonNode event = source.get();
        String observedState = null;
        JsonNode evidenceHash = null;
        List<String> order = List.copyOf(steps.keySet());
        for (int i = order.size() - 1; i >= 0 && observedState == null; i--) {
            String stepId = order.get(i);
            String state = steps.get(stepId).state();
            Optional<CompletedStep> first = completed.stream().filter(c -> c.actionId().equals(stepId)).findFirst();
            if (state != null && first.isPresent()) {
                observedState = state;
                JsonNode hash = first.get().event() == null ? null : first.get().event().get("evidenceHash");
                evidenceHash = hash == null || hash.isNull() ? null : hash;
            }
        }
        return Optional.of(new Facts(referralId,
                event.path("participantId").asString(null),
                event.path("providerId").asString(null),
                event.path("transactionId").asString(null),
                breached.deviationType(), breached.severity(), breached.state(), observedState, evidenceHash));
    }

    /**
     * The hand-off event that first completed the entry step: the plan's required step without a
     * deadline, {@code placed}. When the matcher created that step without its {@code confirm} (L-2,
     * L-13), the event that first completed any step of the referral: every event of a referral
     * carries the same parties and {@code transactionId}.
     */
    private static Optional<JsonNode> entryEvent(Map<String, StepExtras> steps, List<CompletedStep> completed) {
        Optional<JsonNode> entry = completed.stream()
                .filter(c -> c.event() != null && "must".equals(c.requiredBehavior()))
                .filter(c -> steps.containsKey(c.actionId()) && !steps.get(c.actionId()).hasDeadline())
                .map(CompletedStep::event)
                .findFirst();
        return entry.or(() -> completed.stream().map(CompletedStep::event).filter(e -> e != null).findFirst());
    }

    /** The Sygnal report of section 2.4. Field order as the example's. */
    public ObjectNode report(UUID id, Facts facts, String reporterStatus, Instant reportedAt) {
        ObjectNode report = mapper.createObjectNode();
        report.put("@context", SYGNAL_CONTEXT);
        report.put("@type", "sygnal:DeviationReport");
        report.put("id", id.toString());
        report.put("mode", "COUNTER_PARTY");
        report.put("deviationType", facts.deviationType());
        report.put("transitionRef", facts.referralId());
        report.set("reportedBy", party(facts.participantId(), "SEEKER"));
        report.set("against", party(facts.counterpartyId(), "PROVIDER"));
        if (facts.expectedState() != null) {
            report.set("expectedState", state(facts.expectedState()));
        }
        if (facts.observedState() != null) {
            report.set("observedState", state(facts.observedState()));
        }
        if (facts.evidenceHash() != null) {
            report.set("evidenceHash", facts.evidenceHash().deepCopy());
        }
        report.put("severity", facts.severity());
        report.put("reporterStatus", reporterStatus);
        report.put("reportedAt", DateTimeFormatter.ISO_INSTANT.format(reportedAt));
        return report;
    }

    private ObjectNode party(String id, String role) {
        ObjectNode party = mapper.createObjectNode();
        party.put("id", id);
        party.put("role", role);
        return party;
    }

    private ObjectNode state(String code) {
        ObjectNode state = mapper.createObjectNode();
        state.put("@context", CODED_VALUES_CONTEXT);
        state.put("@type", "sygnal:TransitionState");
        state.put("code", code);
        return state;
    }
}
