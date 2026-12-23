package org.openphc.cce.edge.plan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.openphc.cce.protocol.domain.repository.ProtocolDefinitionRepository;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The edge's extensions of each stored plan's steps (C-5, plan-definition.md section 5).
 *
 * <p>A plan is read from {@code protocol_definition.definition} the first time one of its steps is
 * needed, and all its steps are kept, by protocol definition id and step id. A stored plan never
 * changes: a new version is a new row (plan-definition.md section 7). So nothing is ever refreshed.
 *
 * <p>Read through the protocol service's {@link ProtocolDefinitionRepository}, the service that stores
 * the plans. The matcher has a repository of the same simple name; each is injected by its own type.
 */
@Component
public class PlanStepExtras {

    private final ProtocolDefinitionRepository definitions;
    private final Map<UUID, Map<String, StepExtras>> plans = new ConcurrentHashMap<>();

    public PlanStepExtras(ProtocolDefinitionRepository definitions) {
        this.definitions = definitions;
    }

    /**
     * The extras of one step.
     *
     * @return empty when the plan has no step of that id
     * @throws IllegalStateException when no plan is stored under that id
     */
    public Optional<StepExtras> of(UUID protocolDefinitionId, String stepId) {
        return Optional.ofNullable(steps(protocolDefinitionId).get(stepId));
    }

    /**
     * The extras of every step of the plan, by step id, in the plan's order.
     *
     * @throws IllegalStateException when no plan is stored under that id
     */
    public Map<String, StepExtras> steps(UUID protocolDefinitionId) {
        return plans.computeIfAbsent(protocolDefinitionId, this::read);
    }

    private Map<String, StepExtras> read(UUID protocolDefinitionId) {
        JsonNode definition = definitions.findById(protocolDefinitionId)
                .orElseThrow(() -> new IllegalStateException("No protocol_definition " + protocolDefinitionId))
                .getDefinition();
        return steps(definition);
    }

    /** Each top-level action is a step: a plan has no nested actions (P-2). Kept in the plan's order. */
    public static Map<String, StepExtras> steps(JsonNode plan) {
        Map<String, StepExtras> steps = new LinkedHashMap<>();
        for (JsonNode action : plan.path("action")) {
            steps.put(action.path("id").asString(), extras(action));
        }
        return Collections.unmodifiableMap(steps);
    }

    private static StepExtras extras(JsonNode action) {
        String state = null;
        String deviationType = null;
        String severity = null;
        boolean terminal = false;
        for (JsonNode extension : action.path("extension")) {
            switch (extension.path("url").asString()) {
                case PlanExtensions.STATE -> state = extension.path("valueCode").asString(null);
                case PlanExtensions.DEVIATION_TYPE -> deviationType = extension.path("valueCode").asString(null);
                case PlanExtensions.SEVERITY -> severity = extension.path("valueCode").asString(null);
                case PlanExtensions.TERMINAL -> terminal = extension.path("valueBoolean").asBoolean(false);
                default -> {
                    // tolerance-days is the matcher's; any other extension is not the edge's.
                }
            }
        }
        boolean hasDeadline = !action.path("relatedAction").isEmpty();
        return new StepExtras(state, deviationType, severity, terminal, hasDeadline);
    }
}
