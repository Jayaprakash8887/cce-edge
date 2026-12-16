package org.openphc.cce.edge.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openphc.cce.edge.support.PostgresIT;
import org.openphc.cce.matcher.service.ProtocolDefinitionService;
import org.openphc.cce.matcher.service.TriggerMatchingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code POST /edge/v1/events} (C-13, cce-edge-service.md section 7), over HTTP, as the converter posts.
 * Events are built from the contract example, each with its own id and referral.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EventIntakeControllerIT extends PostgresIT {

    private static final Path EXAMPLE = Path.of("../docs/contracts/examples/handoff-cloudevent--on_status-accepted.json");
    private static final Path ROUTINE_PLAN = Path.of("../docs/contracts/examples/plans/referral-routine.json");
    private static final String KEY = "test-intake-key";
    private static final String CLOUDEVENTS_JSON = "application/cloudevents+json";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ProtocolDefinitionService matcherProtocols;

    @MockitoSpyBean
    private TriggerMatchingService triggerMatching;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void refusesARequestWithoutTheKey() throws Exception {
        ObjectNode event = event();

        assertError(post(event.toString(), CLOUDEVENTS_JSON, null), 401, "UNAUTHORIZED", "X-API-Key");
        assertError(post(event.toString(), CLOUDEVENTS_JSON, "wrong-key"), 401, "UNAUTHORIZED", "X-API-Key");
        assertThat(eventLog(event)).isEmpty();
    }

    static Stream<Arguments> invalidEvents() {
        return Stream.of(
                invalid("specversion", e -> e.put("specversion", "0.3")),
                invalid("id", e -> e.remove("id")),
                invalid("source", e -> e.put("source", " ")),
                invalid("subject", e -> e.remove("subject")),
                invalid("time", e -> e.remove("time")),
                invalid("time", e -> e.put("time", "not a time")),
                invalid("data", e -> e.remove("data")),
                invalid("data", e -> e.put("data", "a string")),
                invalid("data.schema", e -> ((ObjectNode) e.get("data")).remove("schema")),
                invalid("data.schema", e -> ((ObjectNode) e.get("data")).put("schema", "cce-edge/handoff-event/2")));
    }

    private static Arguments invalid(String field, Consumer<ObjectNode> change) {
        return Arguments.of(field, change);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidEvents")
    void refusesAnInvalidEventNamingTheField(String field, Consumer<ObjectNode> change) throws Exception {
        ObjectNode event = event();
        String id = event.get("id").asString();
        change.accept(event);

        assertError(post(event.toString(), CLOUDEVENTS_JSON, KEY), 400, "INVALID_EVENT", field);
        assertThat(jdbc.queryForList("SELECT id FROM matcher_event_log WHERE cloudevents_id = ?", id)).isEmpty();
    }

    @Test
    void refusesABodyThatIsNotJson() throws Exception {
        assertError(post("{\"specversion\": ", CLOUDEVENTS_JSON, KEY), 400, "INVALID_EVENT", "body");
    }

    @Test
    void refusesAnotherContentType() throws Exception {
        ObjectNode event = event();

        assertError(post(event.toString(), "text/plain", KEY), 400, "INVALID_EVENT", "Content-Type");
        assertError(post(event.toString(), "application/foo+json", KEY), 400, "INVALID_EVENT", "Content-Type");
        assertThat(eventLog(event)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {CLOUDEVENTS_JSON, "application/json", "application/cloudevents+json; charset=UTF-8"})
    void takesBothContentTypes(String contentType) throws Exception {
        ObjectNode event = unmatchedEvent();

        assertThat(post(event.toString(), contentType, KEY).statusCode()).isEqualTo(202);
        assertThat(eventLog(event)).containsExactly("ZERO_MATCH");
    }

    /** The routine plan's "received" step matches the example: an on_status the seeker received, ACK. */
    @Test
    void acceptsAMatchedEventAndIgnoresItsRepeat() throws Exception {
        loadRoutinePlan();
        ObjectNode event = event();

        assertThat(post(event.toString(), CLOUDEVENTS_JSON, KEY).statusCode()).isEqualTo(202);
        assertThat(eventLog(event)).containsExactly("MATCHED");
        assertThat(jdbc.queryForList("SELECT status FROM protocol_instance WHERE patient_id = ?",
                String.class, event.get("subject").asString())).containsExactly("ACTIVE");

        assertThat(post(event.toString(), CLOUDEVENTS_JSON, KEY).statusCode()).isEqualTo(202);
        assertThat(eventLog(event)).containsExactly("MATCHED");
    }

    @Test
    void acceptsAnEventThatMatchesNothing() throws Exception {
        ObjectNode event = unmatchedEvent();

        assertThat(post(event.toString(), CLOUDEVENTS_JSON, KEY).statusCode()).isEqualTo(202);
        assertThat(eventLog(event)).containsExactly("ZERO_MATCH");
    }

    /** Matching runs after the event log row is written, so the row exists until the rollback. */
    @Test
    void answers503AndKeepsNothingWhenProcessingThrows() throws Exception {
        doThrow(new IllegalStateException("matching failed in a test")).when(triggerMatching).getConditionOnlyTriggers();
        ObjectNode event = unmatchedEvent();

        assertError(post(event.toString(), CLOUDEVENTS_JSON, KEY),
                503, "PROCESSING_FAILED", "the event was not processed; retry");
        assertThat(eventLog(event)).isEmpty();
    }

    /** The contract example with a new event id and a new referral. */
    private static ObjectNode event() throws IOException {
        ObjectNode event = (ObjectNode) JSON.readTree(Files.readString(EXAMPLE));
        String referralId = UUID.randomUUID().toString();
        event.put("id", "on_status/" + UUID.randomUUID() + "/RECEIVED/ACK");
        event.put("subject", referralId);
        ((ObjectNode) event.get("data")).put("referralId", referralId);
        return event;
    }

    /** No plan step reads an action of this name. */
    private static ObjectNode unmatchedEvent() throws IOException {
        ObjectNode event = event();
        ((ObjectNode) event.get("data")).put("action", "not_a_beckn_action");
        return event;
    }

    private void loadRoutinePlan() throws Exception {
        ObjectNode request = JSON.createObjectNode().put("planDefinitionJson", Files.readString(ROUTINE_PLAN));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(url("/v1/protocol/protocol-definitions"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isBetween(200, 299);
        // The matcher's caches would pick the plan up within refresh-interval-ms; this is at once.
        matcherProtocols.refreshProtocolCaches();
    }

    private HttpResponse<String> post(String body, String contentType, String key) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(url("/edge/v1/events"))
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            request.header("X-API-Key", key);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI url(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private List<String> eventLog(JsonNode event) {
        return jdbc.queryForList("SELECT processing_status FROM matcher_event_log WHERE cloudevents_id = ?",
                String.class, event.get("id").asString());
    }

    /** The whole body is compared, so nothing of the request is echoed in it. */
    private static void assertError(HttpResponse<String> response, int status, String code, String message) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(JSON.readTree(response.body())).isEqualTo(JSON.createObjectNode().set("error",
                JSON.createObjectNode().put("code", code).put("message", message)));
    }
}
