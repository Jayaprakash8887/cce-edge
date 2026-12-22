package org.openphc.cce.edge.converter.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openphc.cce.edge.converter.filter.RecordFilterTest.properties;
import static org.openphc.cce.edge.converter.filter.RecordFilterTest.records;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openphc.cce.edge.converter.event.HandoffEvent.Direction;
import org.openphc.cce.edge.converter.event.HandoffEvent.EvidenceHash;
import org.openphc.cce.edge.converter.event.HandoffEvent.Outcome;
import org.openphc.cce.edge.converter.event.HandoffEvent.Role;
import org.openphc.cce.edge.converter.filter.RecordFilter;
import org.openphc.cce.edge.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.edge.converter.record.AuditRecord;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The fields of section 4, from the records ONIX v1.9.4 sent and from records made for one field. */
class HandoffEventBuilderTest {

    static final String A = "trial-a.example.org";
    static final String B = "trial-b.example.org";
    static final Path SCHEMA = Path.of("..", "docs", "contracts", "schemas", "handoff-event.schema.json");

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<String> actions = List.of("confirm", "on_confirm", "on_status", "on_update", "cancel");
    private final RecordFilter filter =
            new RecordFilter(json, new ConverterMetrics(new SimpleMeterRegistry()), properties(A, actions));
    private final HandoffEventBuilder builder = new HandoffEventBuilder(properties(A, actions));

    @Test
    void buildsEveryFieldOfTheCapturedOnStatus() {
        // A, as provider, sent an on_status to B; ONIX answered 200.
        AuditRecord record = records("/otlp/export-mixed.json").get(0);
        String transactionId = text(record, "context", "transactionId");

        HandoffEvent event = build(record);

        assertThat(event.schema()).isEqualTo("cce-edge/handoff-event/1");
        assertThat(event.participantId()).isEqualTo(A);
        assertThat(event.role()).isEqualTo(Role.PROVIDER);
        assertThat(event.direction()).isEqualTo(Direction.SENT);
        assertThat(event.outcome()).isEqualTo(Outcome.ACK);
        assertThat(event.action()).isEqualTo("on_status");
        assertThat(event.referralId()).isEqualTo("trial-referral-" + transactionId);
        assertThat(event.transactionId()).isEqualTo(transactionId);
        assertThat(event.messageId()).isEqualTo(text(record, "context", "messageId"));
        assertThat(event.seekerId()).isEqualTo(B);
        assertThat(event.providerId()).isEqualTo(A);
        assertThat(event.lifecycleState()).isEqualTo("ACTIVE");
        assertThat(event.contractStatus()).isEqualTo("ACTIVE");
        assertThat(event.urgency()).isEqualTo("ROUTINE");
        assertThat(event.reasonCode()).isNull();
        assertThat(event.observedAt()).isEqualTo(record.time().toString()).endsWith("Z");
        assertThat(Instant.parse(event.observedAt())).isEqualTo(record.time());
        assertThat(event.evidenceHash()).isEqualTo(new EvidenceHash("SHA-256", record.checkSum()));
        assertThat(event.adapter()).isEqualTo("bap:trial-a.example.org:onix-a");
    }

    @Test
    void buildsTheCapturedRefusedOnConfirm() {
        // An on_confirm claimed from B that A's BAP receiver refused, 401.
        HandoffEvent event = build(records("/otlp/export-mixed.json").get(2));

        assertThat(event.role()).isEqualTo(Role.SEEKER);
        assertThat(event.direction()).isEqualTo(Direction.RECEIVED);
        assertThat(event.outcome()).isEqualTo(Outcome.NACK);
        assertThat(event.action()).isEqualTo("on_confirm");
        assertThat(event.seekerId()).isEqualTo(A);
        assertThat(event.providerId()).isEqualTo(B);
    }

    @Test
    void takesTheReferralIdFromTheContractIdWithoutACoordinationId() {
        HandoffEvent event = build(record("{\"context\":{\"action\":\"confirm\",\"bapId\":\"" + A + "\",\"bppId\":\""
                + B + "\"},\"message\":{\"contract\":{\"id\":\"contract-9\",\"contractAttributes\":{}}}}", 200));

        assertThat(event.referralId()).isEqualTo("contract-9");
    }

    @Test
    void readsTheReasonCode() {
        HandoffEvent event = build(record("{\"context\":{\"action\":\"on_update\",\"bapId\":\"" + A + "\"},"
                + "\"message\":{\"contract\":{\"contractAttributes\":{\"coordinationId\":\"r-1\","
                + "\"deviation\":{\"reasonCode\":{\"code\":\"PATIENT_UNREACHABLE\"}}}}}}", 200));

        assertThat(event.reasonCode()).isEqualTo("PATIENT_UNREACHABLE");
    }

    @Test
    void leavesAbsentOptionalFieldsOutOfTheJson() {
        HandoffEvent event = build(new AuditRecord(
                "{\"context\":{\"action\":\"cancel\",\"messageId\":\"m\",\"transactionId\":\"t\",\"bapId\":\"" + A
                        + "\",\"bppId\":\"" + B + "\"},\"message\":{\"contract\":{\"id\":\"c-1\"}}}",
                Instant.parse("2026-12-05T10:14:07Z"), "request", 200, A, B, "bap:" + A + ":onix", ""));

        JsonNode node = json.valueToTree(event);

        assertThat(node.propertyNames()).containsExactly("schema", "participantId", "role", "direction", "outcome",
                "action", "referralId", "transactionId", "messageId", "seekerId", "providerId", "observedAt",
                "adapter");
        assertThat(node.path("observedAt").asString()).isEqualTo("2026-12-05T10:14:07Z");
    }

    @ParameterizedTest
    @CsvSource({
            "200, ACK", "202, ACK", "299, ACK",
            "400, NACK", "401, NACK", "407, NACK", "408, NO_RESPONSE", "409, NACK", "428, NACK",
            "429, NO_RESPONSE", "430, NACK", "499, NACK",
            "500, NO_RESPONSE", "502, NO_RESPONSE", "599, NO_RESPONSE",
            "100, NACK", "199, NACK", "300, NACK", "399, NACK"})
    void mapsTheStatusCodeToTheOutcome(int status, Outcome outcome) {
        assertThat(HandoffEventBuilder.outcome(status)).isEqualTo(outcome);
    }

    @Test
    void mapsNoStatusCodeToNack() {
        assertThat(HandoffEventBuilder.outcome(null)).isEqualTo(Outcome.NACK);
    }

    @Test
    void buildsEventsValidAgainstTheContractSchema() throws IOException {
        Schema schema;
        try (InputStream in = Files.newInputStream(SCHEMA)) {
            schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(in);
        }
        List<AuditRecord> handoffs = List.of(
                records("/otlp/export-mixed.json").get(0),
                records("/otlp/export-mixed.json").get(2),
                records("/otlp/export-confirm.json").get(0));

        for (AuditRecord record : handoffs) {
            HandoffEvent event = build(record);
            assertThat(schema.validate(json.valueToTree(event))).as(event.action()).isEmpty();
        }
        // The schema is closed, so an extra field would be refused: the check has teeth.
        JsonNode extended = ((tools.jackson.databind.node.ObjectNode) json.valueToTree(build(handoffs.get(0))))
                .put("patientName", "x");
        assertThat(schema.validate(extended)).isNotEmpty();
    }

    @Test
    void readsOnlyTheListedPaths() {
        assertThat(HandoffEventBuilder.BODY_PATHS).doesNotHaveDuplicates().allSatisfy(path ->
                assertThat(path).matches("(context|message\\.contract)(\\.[A-Za-z]+)+"));
    }

    private HandoffEvent build(AuditRecord record) {
        return builder.build((Handoff) filter.apply(record));
    }

    private static AuditRecord record(String body, int status) {
        return new AuditRecord(body, Instant.EPOCH, "request", status, A, B, "bap:" + A + ":onix", "c");
    }

    private String text(AuditRecord record, String... path) {
        JsonNode node = json.readTree(record.body());
        for (String name : path) {
            node = node.path(name);
        }
        return node.asString();
    }
}
