package org.openphc.cce.edge.converter.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openphc.cce.edge.converter.filter.RecordFilterTest.properties;
import static org.openphc.cce.edge.converter.filter.RecordFilterTest.records;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openphc.cce.common.event.CloudEventMessage;
import org.openphc.cce.edge.converter.filter.RecordFilter;
import org.openphc.cce.edge.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.edge.converter.record.AuditRecord;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The matcher's CloudEvent of section 5, checked against the contract example. */
class CloudEventBuilderTest {

    static final Path EXAMPLE =
            Path.of("..", "docs", "contracts", "examples", "handoff-cloudevent--on_status-accepted.json");

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<String> actions = List.of("confirm", "on_confirm", "on_status", "on_update", "cancel");

    /** The example is the event as JSON, as the matcher's Kafka consumer read it in the central CCE. */
    @Test
    void turnsTheRecordIntoExactlyTheContractExample() throws Exception {
        // src/test/resources/records/on_status-accepted.json: B's on_status received by A.
        AuditRecord record = records("/records/on_status-accepted.json").get(0);

        CloudEventMessage event = convert("hmis-a.example.org", record);

        JsonNode expected = json.readTree(Files.readString(EXAMPLE));
        assertThat((JsonNode) json.valueToTree(event)).isEqualTo(expected);
        assertThat(json.readValue(Files.readString(EXAMPLE), CloudEventMessage.class))
                .usingRecursiveComparison().isEqualTo(event);
    }

    /** The example's data is a valid hand-off event of the contract schema. */
    @Test
    void theContractExamplesDataIsAValidHandoffEvent() throws Exception {
        try (InputStream schema = Files.newInputStream(HandoffEventBuilderTest.SCHEMA)) {
            assertThat(SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema)
                    .validate(json.readTree(Files.readString(EXAMPLE)).path("data"))).isEmpty();
        }
    }

    @Test
    void namesEachEventByActionMessageDirectionAndOutcome() {
        // A confirm and its on_confirm share the message id, so the action keeps their ids apart.
        String confirm = "{\"context\":{\"action\":\"confirm\",\"messageId\":\"m-1\",\"bapId\":\"a\",\"bppId\":\"b\"}}";
        String onConfirm = confirm.replace("\"confirm\"", "\"on_confirm\"");

        assertThat(convert("a", record(confirm, 200, "a", "b")).getId()).isEqualTo("confirm/m-1/SENT/ACK");
        assertThat(convert("a", record(onConfirm, 200, "b", "a")).getId()).isEqualTo("on_confirm/m-1/RECEIVED/ACK");
        assertThat(convert("a", record(confirm, 503, "a", "b")).getId()).isEqualTo("confirm/m-1/SENT/NO_RESPONSE");
    }

    @Test
    void setsOnlyThePropertiesOfSection5() {
        CloudEventMessage event = convert("trial-a.example.org", records("/otlp/export-confirm.json").get(0));

        JsonNode node = json.valueToTree(event);

        assertThat(node.propertyNames()).containsExactlyInAnyOrder("specversion", "id", "source", "type", "subject", "time",
                "datacontenttype", "correlationid", "data");
        assertThat(event.getSource()).isEqualTo("trial-a.example.org");
        assertThat(event.getType()).isEqualTo("network.sygnal.handoff.confirm");
        assertThat(event.getSubject()).isEqualTo(node.path("data").path("referralId").asString());
        assertThat(event.getTime().toInstant().toString()).isEqualTo(node.path("data").path("observedAt").asString());
        assertThat(event.getCorrelationid()).isEqualTo(node.path("data").path("transactionId").asString());
    }

    private CloudEventMessage convert(String participantId, AuditRecord record) {
        RecordFilter filter = new RecordFilter(json, new ConverterMetrics(new SimpleMeterRegistry()),
                properties(participantId, actions));
        HandoffEvent event = new HandoffEventBuilder(properties(participantId, actions))
                .build((Handoff) filter.apply(record));
        return new CloudEventBuilder(json).build(event);
    }

    private static AuditRecord record(String body, int status, String sender, String receiver) {
        return new AuditRecord(body, java.time.Instant.EPOCH, "request", status, sender, receiver, "bap:a:onix", "c");
    }
}
