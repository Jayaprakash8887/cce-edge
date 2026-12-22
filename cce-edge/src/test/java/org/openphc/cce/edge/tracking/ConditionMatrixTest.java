package org.openphc.cce.edge.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openphc.cce.common.fhir.FhirExpressionEvaluator;
import org.openphc.cce.common.fhir.PlanDefinitionParser;
import org.openphc.cce.common.fhir.PlanDefinitionParser.ConditionOnlyTriggerInfo;
import org.openphc.cce.edge.support.Plans;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Which steps each hand-off event completes in each of the four plans (plan-definition.md section 6.1,
 * D-29, L-16), evaluated as the matcher evaluates them: the condition-only triggers its parser extracts
 * from the plan, run by its {@link FhirExpressionEvaluator} against the event's {@code data}. The rows
 * are those of {@code check.py}'s check 3, which this test replaces.
 */
class ConditionMatrixTest {

    /** The plans, in the order of each row's expected steps. */
    private static final List<String> PLANS =
            List.of("referral-routine", "referral-urgent", "referral-emergency", "referral-routine-demo");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FhirExpressionEvaluator MATCHER = new FhirExpressionEvaluator(FhirContext.forR4());
    private static final String R = "RECEIVED";
    /** In a row, the same steps as in the routine plan. */
    private static final String SAME = null;

    private static final Map<String, List<ConditionOnlyTriggerInfo>> TRIGGERS = new LinkedHashMap<>();

    @BeforeAll
    static void readPlans() throws Exception {
        PlanDefinitionParser parser = new PlanDefinitionParser(FhirContext.forR4());
        for (String plan : PLANS) {
            TRIGGERS.put(plan, parser.extractConditionOnlyTriggers(parser.parse(Plans.example(plan).toString())));
        }
    }

    /** Every step of every plan has a condition-only trigger, so the matcher evaluates each against every event. */
    @Test
    void everyStepIsMatchedByItsConditionAlone() {
        for (String plan : PLANS) {
            assertThat(TRIGGERS.get(plan)).extracting(ConditionOnlyTriggerInfo::actionId).as(plan)
                    .containsExactlyInAnyOrder("placed", "received", "accepted", "attended", "completed",
                            "no_show", "declined", "cancelled");
            assertThat(TRIGGERS.get(plan)).extracting(ConditionOnlyTriggerInfo::conditionLanguage).as(plan)
                    .containsOnly("text/jsonlogic");
        }
    }

    /**
     * One row: an event, and the steps it completes in the routine, urgent, emergency and demonstration
     * plans, space-separated; {@code SAME} for the routine plan's steps.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("matrix")
    void completesTheStepsSection61Gives(String description, ObjectNode event, String routine, String urgent,
                                         String emergency, String demonstration) {
        String[] expected = {routine, urgent, emergency, demonstration};
        for (int i = 0; i < PLANS.size(); i++) {
            String want = expected[i] == null ? routine : expected[i];
            assertThat(stepsCompleted(PLANS.get(i), event)).as("%s in %s", description, PLANS.get(i))
                    .containsExactlyInAnyOrder(want.isBlank() ? new String[0] : want.split(" "));
        }
    }

    static Stream<Arguments> matrix() {
        return Stream.of(
                row("confirm, routine", ev("confirm", "SENT", "ACK", "urgency", "ROUTINE"), "placed", "", "", "placed"),
                row("confirm, no urgency", ev("confirm", "SENT", "ACK"), "placed", "", "", "placed"),
                row("confirm unanswered, urgent", ev("confirm", "SENT", "NO_RESPONSE", "urgency", "URGENT"), "", "placed", "", ""),
                row("confirm, emergency", ev("confirm", "SENT", "ACK", "urgency", "EMERGENCY"), "", "", "placed", ""),
                row("confirm refused", ev("confirm", "SENT", "NACK", "urgency", "ROUTINE"), "", "", "", ""),
                row("on_confirm", ev("on_confirm", R, "ACK"), "received", SAME, SAME, SAME),
                row("on_confirm declining", ev("on_confirm", R, "ACK", "lifecycleState", "PROVIDER_CANCELLED"),
                        "received declined", SAME, SAME, SAME),
                row("on_status booking confirmed", ev("on_status", R, "ACK", "lifecycleState", "BOOKING_CONFIRMED"),
                        "received accepted", SAME, SAME, SAME),
                row("on_status attended", ev("on_status", R, "ACK", "lifecycleState", "ATTENDED"),
                        "received accepted attended", SAME, SAME, SAME),
                row("on_status no-show", ev("on_status", R, "ACK", "lifecycleState", "NO_SHOW"),
                        "received accepted no_show", SAME, SAME, SAME),
                row("on_status closed", ev("on_status", R, "ACK", "lifecycleState", "CLOSED"),
                        "received accepted attended completed", SAME, SAME, SAME),
                row("on_update complete", ev("on_update", R, "ACK", "contractStatus", "COMPLETE"),
                        "received accepted attended completed", SAME, SAME, SAME),
                row("on_status refused", ev("on_status", R, "ACK", "lifecycleState", "CANCELLED", "reasonCode", "TARGET_REFUSED"),
                        "received declined", SAME, SAME, SAME),
                row("on_status cancelled", ev("on_status", R, "ACK", "lifecycleState", "CANCELLED"),
                        "received cancelled", SAME, SAME, SAME),
                row("cancel by seeker", ev("cancel", "SENT", "ACK"), "cancelled", SAME, SAME, SAME),
                // An answer with an urgency matches only that urgency's plans; one without matches every plan (L-16).
                row("on_confirm, routine", ev("on_confirm", R, "ACK", "urgency", "ROUTINE"), "received", "", "", "received"),
                row("on_status booking confirmed, urgent",
                        ev("on_status", R, "ACK", "lifecycleState", "BOOKING_CONFIRMED", "urgency", "URGENT"),
                        "", "received accepted", "", ""),
                row("on_status closed, emergency", ev("on_status", R, "ACK", "lifecycleState", "CLOSED", "urgency", "EMERGENCY"),
                        "", "", "received accepted attended completed", ""),
                row("on_status refused, emergency",
                        ev("on_status", R, "ACK", "lifecycleState", "CANCELLED", "reasonCode", "TARGET_REFUSED", "urgency", "EMERGENCY"),
                        "", "", "received declined", ""),
                row("on_status no-show, routine", ev("on_status", R, "ACK", "lifecycleState", "NO_SHOW", "urgency", "ROUTINE"),
                        "received accepted no_show", "", "", "received accepted no_show"),
                row("cancel by seeker, urgent", ev("cancel", "SENT", "ACK", "urgency", "URGENT"), "", "cancelled", "", ""),
                row("on_status, unknown urgency", ev("on_status", R, "ACK", "lifecycleState", "BOOKING_CONFIRMED", "urgency", "STAT"),
                        "", "", "", ""),
                row("on_status refused by ONIX", ev("on_status", R, "NACK", "lifecycleState", "BOOKING_CONFIRMED"),
                        "", SAME, SAME, SAME),
                row("provider side, on_status sent",
                        ev("on_status", "SENT", "ACK", "role", "PROVIDER", "lifecycleState", "BOOKING_CONFIRMED"),
                        "", SAME, SAME, SAME),
                row("provider side, confirm received", ev("confirm", R, "ACK", "role", "PROVIDER", "urgency", "ROUTINE"),
                        "", "", "", ""));
    }

    private List<String> stepsCompleted(String plan, ObjectNode event) {
        return TRIGGERS.get(plan).stream()
                .filter(trigger -> MATCHER.evaluate(trigger.conditionLanguage(), trigger.conditionExpression(), event))
                .map(ConditionOnlyTriggerInfo::actionId)
                .toList();
    }

    private static Arguments row(String description, ObjectNode event, String routine, String urgent,
                                 String emergency, String demonstration) {
        return Arguments.of(description, event, routine, urgent, emergency, demonstration);
    }

    /** A hand-off event's data, as {@code check.py}'s {@code ev} builds it, with the fields given in pairs. */
    private static ObjectNode ev(String action, String direction, String outcome, String... fields) {
        ObjectNode event = JSON.createObjectNode()
                .put("schema", "cce-edge/handoff-event/1")
                .put("participantId", "hmis-a.example.org")
                .put("role", "SEEKER")
                .put("direction", direction)
                .put("outcome", outcome)
                .put("action", action)
                .put("referralId", "3e9b7c1a-5d2f-4a8e-9b6c-1f0e2d3c4b5a")
                .put("transactionId", "b1f0c2d3-e4a5-4b6c-9d7e-8f9a0b1c2d3e")
                .put("messageId", "m-1")
                .put("seekerId", "hmis-a.example.org")
                .put("providerId", "hmis-b.example.org")
                .put("observedAt", "2026-12-02T09:14:07Z")
                .put("adapter", "bap:hmis-a.example.org:onix-hmis-a");
        List<String> pairs = Arrays.asList(fields);
        for (int i = 0; i < pairs.size(); i += 2) {
            event.put(pairs.get(i), pairs.get(i + 1));
        }
        return event;
    }
}
