package org.openphc.cce.edge.sygnal.listener;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openphc.cce.edge.support.PostgresIT;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation.ReporterStatus;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviationRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Sygnal listener on PostgreSQL (C-16, sygnal-exchange.md section 3): its own port, both ways;
 * a flag refused (R-21); each step of section 3.1 (R-22). The body is the contract's example
 * {@code on_flag}, addressed to a deviation the test stores.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SygnalListenerIT extends PostgresIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path ON_FLAG =
            Path.of("..", "docs", "contracts", "examples", "deviation-on-flag--acknowledged.json");
    /** The served facility, as in application-test.yml, and the example's provider. */
    private static final String SEEKER = "hmis-a.example.org";
    private static final String PROVIDER = "hmis-b.example.org";

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int mainPort;

    @Autowired
    private SygnalPortConfig sygnalPort;

    @Autowired
    private SygnalDeviationRepository deviations;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MeterRegistry meters;

    private SygnalDeviation deviation;

    @BeforeEach
    void storeDeviation() {
        deviation = deviation(SEEKER);
    }

    @Test
    void anOnFlagStoresTheRespondentsStatusAndItsTimeAndNothingElse() throws Exception {
        double before = received("ACK");
        OffsetDateTime sent = OffsetDateTime.now();

        HttpResponse<String> answer = post(sygnalPort.localPort(), "/sygnal/receiver", onFlag());

        assertThat(answer.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(answer.body());
        assertThat(body.at("/message/status").asString()).isEqualTo("ACK");
        assertThat(body.at("/message/messageId").asString()).isEqualTo("0f1e2d3c-4b5a-4968-8776-655443322110");
        assertThat(body.at("/message").has("error")).isFalse();
        SygnalDeviation stored = deviations.findById(deviation.getId()).orElseThrow();
        assertThat(stored.getRespondentStatus()).isEqualTo("ACKNOWLEDGED");
        assertThat(stored.getRespondentStatusAt()).isAfterOrEqualTo(sent.truncatedTo(ChronoUnit.MILLIS));
        assertThat(stored).usingRecursiveComparison()
                .ignoringFields("respondentStatus", "respondentStatusAt", "updatedAt", "createdAt")
                .isEqualTo(deviation);
        assertThat(received("ACK")).isEqualTo(before + 1);
    }

    @Test
    void aLaterOnFlagReplacesTheStatus() throws Exception {
        post(sygnalPort.localPort(), "/", onFlag());
        ObjectNode resolved = onFlag();
        ((ObjectNode) resolved.get("message")).put("respondentStatus", "RESOLVED");

        assertThat(post(sygnalPort.localPort(), "/", resolved).statusCode()).isEqualTo(200);

        assertThat(deviations.findById(deviation.getId()).orElseThrow().getRespondentStatus()).isEqualTo("RESOLVED");
    }

    /** The message is handled by its action, whatever the path (D-20). */
    @ParameterizedTest
    @ValueSource(strings = {"/", "/sygnal/receiver", "/sygnal/deviation/on_flag", "/actuator/health",
            "/v1/protocol/protocol-definitions"})
    void theSygnalPortTakesAnOnFlagAtAnyPath(String path) throws Exception {
        assertThat(post(sygnalPort.localPort(), path, onFlag()).statusCode()).isEqualTo(200);
    }

    /** Nothing else is served on the Sygnal port (N-8). */
    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/v1/protocol/protocol-definitions"})
    void theSygnalPortServesNothingElse(String path) throws Exception {
        assertThat(get(mainPort, path).statusCode()).isEqualTo(200);
        assertThat(get(sygnalPort.localPort(), path).statusCode()).isNotEqualTo(200);
    }

    /** And the listener is served on no other port. */
    @Test
    void theListenerIsNotServedOnTheMainPort() throws Exception {
        assertThat(post(mainPort, SygnalListenerController.PATH, onFlag()).statusCode()).isEqualTo(404);
        assertThat(deviations.findById(deviation.getId()).orElseThrow().getRespondentStatus()).isNull();
    }

    /** A flag goes to the HMIS, not the edge (D-23, R-21). */
    @Test
    void aFlagIsRefused() throws Exception {
        ObjectNode flag = onFlag();
        ((ObjectNode) flag.get("context")).put("action", "sygnal/deviation/flag");

        HttpResponse<String> answer = post(sygnalPort.localPort(), "/", flag);

        assertRefused(answer, "INVALID_CONTEXT");
        assertThat(JSON.readTree(answer.body()).at("/message/messageId").asString())
                .isEqualTo("0f1e2d3c-4b5a-4968-8776-655443322110");
    }

    @Test
    void aBodyThatIsNotAMessageIsRefused() throws Exception {
        HttpResponse<String> notJson = post(sygnalPort.localPort(), "/", "not json");
        assertRefused(notJson, "INVALID_CONTEXT");
        assertThat(JSON.readTree(notJson.body()).at("/message").has("messageId")).isFalse();
        assertRefused(post(sygnalPort.localPort(), "/", "{}"), "INVALID_CONTEXT");
    }

    @Test
    void anOnFlagForAnotherFacilityIsRefused() throws Exception {
        double before = received("INVALID_CONTEXT");
        ObjectNode other = onFlag();
        ((ObjectNode) other.get("context")).put("receiverId", "hmis-c.example.org");

        assertRefused(post(sygnalPort.localPort(), "/", other), "INVALID_CONTEXT");
        assertThat(received("INVALID_CONTEXT")).isEqualTo(before + 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "not-a-uuid", "another facility's"})
    void anOnFlagForAnUnknownDeviationIsRefused(String which) throws Exception {
        String id = switch (which) {
            case "unknown" -> UUID.randomUUID().toString();
            case "not-a-uuid" -> "not-a-uuid";
            default -> deviation("hmis-c.example.org").getId().toString();
        };
        ObjectNode unknown = onFlag();
        ((ObjectNode) unknown.get("message")).put("id", id);

        assertRefused(post(sygnalPort.localPort(), "/", unknown), "UNKNOWN_DEVIATION");
    }

    @Test
    void anOnFlagFromAnotherPartyIsRefused() throws Exception {
        ObjectNode other = onFlag();
        ((ObjectNode) other.get("context")).put("senderId", "hmis-c.example.org");

        assertRefused(post(sygnalPort.localPort(), "/", other), "PARTY_MISMATCH");
    }

    /** A {@code 400} NACK with the code, the request's messageId echoed, and the deviation untouched. */
    private void assertRefused(HttpResponse<String> answer, String code) {
        assertThat(answer.statusCode()).isEqualTo(400);
        JsonNode body = JSON.readTree(answer.body());
        assertThat(body.at("/message/status").asString()).isEqualTo("NACK");
        assertThat(body.at("/message/error/code").asString()).isEqualTo(code);
        assertThat(body.at("/message/error/message").asString()).isNotBlank();
        SygnalDeviation stored = deviations.findById(deviation.getId()).orElseThrow();
        assertThat(stored.getRespondentStatus()).isNull();
        assertThat(stored.getRespondentStatusAt()).isNull();
    }

    /** The contract's example, answering the stored deviation. */
    private ObjectNode onFlag() throws IOException {
        ObjectNode onFlag = (ObjectNode) JSON.readTree(Files.readString(ON_FLAG));
        ((ObjectNode) onFlag.get("message")).put("id", deviation.getId().toString());
        return onFlag;
    }

    /** A deviation this participant raised against the example's provider, with its step. */
    private SygnalDeviation deviation(String participantId) {
        UUID plan = UUID.randomUUID();
        UUID enrolment = UUID.randomUUID();
        UUID step = UUID.randomUUID();
        jdbc.sql("INSERT INTO protocol_definition (id, url, version, status, definition)"
                + " VALUES (:id, :url, '1.0.0', 'ACTIVE', '{}')")
                .param("id", plan).param("url", "urn:test:" + plan).update();
        jdbc.sql("INSERT INTO protocol_instance (id, patient_id, protocol_definition_id, enrolled_at, status)"
                + " VALUES (:id, :referral, :plan, now(), 'ACTIVE')")
                .param("id", enrolment).param("referral", "referral-" + step).param("plan", plan).update();
        jdbc.sql("INSERT INTO step_instance (id, protocol_instance_id, action_id, step_status, required_behavior)"
                + " VALUES (:id, :enrolment, 'accepted', 'NOT_STARTED', 'must')")
                .param("id", step).param("enrolment", enrolment).update();
        ObjectNode report = JSON.createObjectNode().put("reporterStatus", "OPEN");
        return deviations.save(SygnalDeviation.builder()
                .id(UUID.randomUUID())
                .participantId(participantId)
                .counterpartyId(PROVIDER)
                .referralId("referral-" + step)
                .stepInstanceId(step)
                .deviationType("SLA_BREACH")
                .severity("MEDIUM")
                .expectedState("ACCEPTED")
                .observedState("PLACED")
                .reporterStatus(ReporterStatus.OPEN)
                .report(report)
                .build());
    }

    private double received(String result) {
        return meters.counter("cce.edge.on_flag.received", "result", result).count();
    }

    private HttpResponse<String> post(int port, String path, Object body) throws Exception {
        String text = body instanceof String s ? s : JSON.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(text)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(int port, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
