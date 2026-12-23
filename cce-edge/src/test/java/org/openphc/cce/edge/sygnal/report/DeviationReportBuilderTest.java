package org.openphc.cce.edge.sygnal.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.contracts.SygnalExamplesTest;
import org.openphc.cce.edge.plan.PlanStepExtras;
import org.openphc.cce.edge.plan.StepExtras;
import org.openphc.cce.edge.sygnal.report.DeviationReportBuilder.Facts;
import org.openphc.cce.edge.sygnal.report.ReferralReader.CompletedStep;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The values of a raised deviation (sygnal-exchange.md section 2.3) and its flag (section 2.4), from
 * the routine plan: the builder gives the contract's flag example, valid against the Sygnal v0.9
 * {@code flag} request schema.
 */
class DeviationReportBuilderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path EXAMPLES = Path.of("..", "docs", "contracts", "examples");
    private static final String REFERRAL = "3e9b7c1a-5d2f-4a8e-9b6c-1f0e2d3c4b5a";
    private static final String TRANSACTION = "b1f0c2d3-e4a5-4b6c-9d7e-8f9a0b1c2d3e";
    private static final String HASH = "9f2c1d0b7a6e5f4c3b2a19080706050403020100ffeeddccbbaa998877665544";
    private static final OffsetDateTime PLACED = OffsetDateTime.parse("2026-12-02T08:00:00Z");

    private final DeviationReportBuilder builder = new DeviationReportBuilder(null, null, JSON);
    private final Map<String, StepExtras> plan = plan("referral-routine");

    @Test
    void givesTheContractsFlagExample() throws Exception {
        List<CompletedStep> completed = List.of(
                completed("placed", "must", 0, event("confirm", HASH)),
                completed("received", "must", 1, event("on_confirm", null)));

        Facts facts = DeviationReportBuilder.facts(REFERRAL, plan.get("accepted"), plan, completed).orElseThrow();
        ObjectNode report = builder.report(UUID.fromString("9d2b6a70-1c3e-4f5a-8b7c-6d5e4f3a2b1c"), facts, "OPEN",
                Instant.parse("2026-12-05T08:00:05Z"));
        ObjectNode flag = new FlagMessageFactory(JSON, "sygnal-pilot",
                Clock.fixed(Instant.parse("2026-12-05T08:00:16Z"), ZoneOffset.UTC))
                .flag(report, facts.participantId(), facts.counterpartyId(), facts.transactionId());

        JsonNode example = JSON.readTree(Files.readString(EXAMPLES.resolve("deviation-flag--accepted-overdue.json")));
        // The two values the edge does not choose: the sender sets the address, and each flag gets a new id.
        ObjectNode context = (ObjectNode) flag.path("context");
        assertThat(context.path("messageId").asString()).matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
        context.set("messageId", example.path("context").path("messageId"));
        context.set("receiverUri", example.path("context").path("receiverUri"));

        assertThat(flag).isEqualTo(example);
        assertThat(SygnalExamplesTest.requestSchema(FlagMessageFactory.ACTION).validate(flag)).isEmpty();
        // Fields in the example's order.
        assertThat(List.copyOf(propertyNames(report))).containsExactlyElementsOf(propertyNames(example.path("message")));
    }

    @Test
    void leavesOutTheExpectedStateOfAStepWithNone() {
        List<CompletedStep> completed = List.of(completed("placed", "must", 0, event("confirm", HASH)));

        Facts facts = DeviationReportBuilder.facts(REFERRAL, plan.get("received"), plan, completed).orElseThrow();
        ObjectNode report = builder.report(UUID.randomUUID(), facts, "OPEN", Instant.parse("2026-12-02T08:01:00Z"));

        assertThat(facts.deviationType()).isEqualTo("NOT_RECEIVED");
        assertThat(report.has("expectedState")).isFalse();
        assertThat(report.path("observedState").path("code").asString()).isEqualTo("PLACED");
    }

    /** observedState is the furthest step, in plan order, with a state and a completed instance. */
    @Test
    void observesTheFurthestCompletedStepWithAState() {
        List<CompletedStep> completed = new ArrayList<>(List.of(
                completed("placed", "must", 0, event("confirm", HASH)),
                completed("received", "must", 1, event("on_confirm", null)),
                completed("accepted", "must", 2, event("on_status", null))));

        Facts accepted = DeviationReportBuilder.facts(REFERRAL, plan.get("attended"), plan, completed).orElseThrow();
        assertThat(accepted.observedState()).isEqualTo("ACCEPTED");
        // The event that completed accepted carried no evidenceHash.
        assertThat(accepted.evidenceHash()).isNull();

        // A repeated report completes received again; it is not a step with a state.
        completed.add(completed("received", "must", 3, event("on_status", "a".repeat(64))));
        assertThat(DeviationReportBuilder.facts(REFERRAL, plan.get("attended"), plan, completed).orElseThrow()
                .observedState()).isEqualTo("ACCEPTED");
    }

    /**
     * The parties and transactionId come from the event that first completed placed. When the matcher
     * created placed without its confirm (L-2), from the referral's first event.
     */
    @Test
    void takesThePartiesFromTheEntryStepsEventOrTheFirstEvent() {
        JsonNode confirm = event("confirm", HASH);
        ((ObjectNode) confirm).put("transactionId", "from-confirm");
        JsonNode report = event("on_status", null);
        ((ObjectNode) report).put("transactionId", "from-report");

        assertThat(DeviationReportBuilder.facts(REFERRAL, plan.get("attended"), plan, List.of(
                completed("received", "must", 0, report),
                completed("placed", "must", 1, confirm))).orElseThrow().transactionId()).isEqualTo("from-confirm");
        assertThat(DeviationReportBuilder.facts(REFERRAL, plan.get("attended"), plan, List.of(
                completed("received", "must", 0, report),
                completed("accepted", "must", 0, report))).orElseThrow().transactionId()).isEqualTo("from-report");
        assertThat(DeviationReportBuilder.facts(REFERRAL, plan.get("attended"), plan, List.of())).isEmpty();
    }

    private static Map<String, StepExtras> plan(String name) {
        try {
            return PlanStepExtras.steps(JSON.readTree(Files.readString(EXAMPLES.resolve("plans").resolve(name + ".json"))));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static CompletedStep completed(String step, String required, int minutes, JsonNode event) {
        return new CompletedStep(step, required, PLACED.plusMinutes(minutes), event);
    }

    /** A hand-off event of A's referral to B, as the matcher keeps it in matcher_event_log.data. */
    private static JsonNode event(String action, String hash) {
        ObjectNode event = JSON.createObjectNode();
        event.put("schema", "cce-edge/handoff-event/1");
        event.put("participantId", "hmis-a.example.org");
        event.put("role", "SEEKER");
        event.put("action", action);
        event.put("referralId", REFERRAL);
        event.put("transactionId", TRANSACTION);
        event.put("seekerId", "hmis-a.example.org");
        event.put("providerId", "hmis-b.example.org");
        if (hash != null) {
            ObjectNode evidence = event.putObject("evidenceHash");
            evidence.put("algorithm", "SHA-256");
            evidence.put("value", hash);
        }
        return event;
    }

    private static List<String> propertyNames(JsonNode node) {
        return List.copyOf(node.propertyNames());
    }
}
