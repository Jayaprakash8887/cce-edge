package org.openphc.cce.edge.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.support.HandoffEvents;
import org.openphc.cce.edge.support.Plans;
import org.openphc.cce.edge.support.TrackingIT;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Posting and versioning plans through the reused protocol service (AT-12; plan-definition.md sections
 * 4 and 7, R-10, R-11).
 */
class PlanVersionsIT extends TrackingIT {

    /** AT-12 (a): a {@code relatedAction} other than {@code after-end} is refused, and nothing is stored. */
    @Test
    void refusesARelationshipOtherThanAfterEnd() throws Exception {
        ObjectNode plan = Plans.copy("referral-routine-demo",
                copy -> ((ObjectNode) step(copy, "accepted").get("relatedAction").get(0))
                        .put("relationship", "before-start"));

        HttpResponse<String> answer = plans.postAnswer(plan.toString());

        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(400);
        assertThat(stored(plan)).isZero();
    }

    /** AT-12 (b): the same url and version again is refused, and no second row is stored. */
    @Test
    void refusesTheSameVersionAgain() throws Exception {
        ObjectNode plan = Plans.copy("referral-routine-demo", copy -> { });
        remember(plans.post(plan.toString()));

        HttpResponse<String> answer = plans.postAnswer(plan.toString());

        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(400);
        assertThat(stored(plan)).isEqualTo(1);
    }

    /**
     * AT-12 (c): the previous version is retired first, then the new one posted (section 7). A referral
     * placed after the matcher's refresh takes the new version's deadlines, and the retired version
     * matches no event.
     */
    @Test
    void aNewVersionSetsTheDeadlinesOfNewReferrals() throws Exception {
        ObjectNode first = Plans.copy("referral-routine-demo", copy -> { });
        UUID firstId = plans.post(first.toString());
        plans.retire(firstId);
        ObjectNode second = first.deepCopy().put("version", "1.1.0");
        ((ObjectNode) step(second, "accepted").get("relatedAction").get(0).get("offsetDuration")).put("value", 7);
        UUID secondId = remember(plans.post(second.toString()));

        HandoffEvents r2 = HandoffEvents.referral("ROUTINE", 1);
        deliver(r2.confirm());

        assertThat(jdbc.queryForList("SELECT version || ' ' || status FROM protocol_definition WHERE url = ? ORDER BY version",
                String.class, first.get("url").asString())).containsExactly("1.0.0 RETIRED", "1.1.0 ACTIVE");
        assertThat(steps(r2, secondId, "accepted")).extracting(Step::due).containsExactly(afterPlacement(r2, 7));
        assertThat(enrolments(r2, firstId)).isEmpty();
    }

    /** The plan's step with the given id. */
    private static ObjectNode step(ObjectNode plan, String id) {
        for (JsonNode action : plan.get("action")) {
            if (id.equals(action.get("id").asString())) {
                return (ObjectNode) action;
            }
        }
        throw new IllegalArgumentException("no step " + id);
    }

    /** How many rows of {@code protocol_definition} hold the plan's url and version. */
    private int stored(ObjectNode plan) {
        return jdbc.queryForObject("SELECT count(*) FROM protocol_definition WHERE url = ? AND version = ?",
                Integer.class, plan.get("url").asString(), plan.get("version").asString());
    }
}
