package org.openphc.cce.converter.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openphc.cce.converter.filter.RecordFilterTest.properties;
import static org.openphc.cce.converter.filter.RecordFilterTest.records;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openphc.cce.converter.filter.RecordFilter;
import org.openphc.cce.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.converter.metrics.ConverterMetrics;
import org.openphc.cce.converter.record.AuditRecord;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The CloudEvent of section 5, checked against the contract example. */
class CloudEventBuilderTest {

    static final Path EXAMPLE =
            Path.of("..", "docs", "contracts", "examples", "handoff-cloudevent--on_status-accepted.json");

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<String> actions = List.of("confirm", "on_confirm", "on_status", "on_update", "cancel");

    @Test
    void turnsTheRecordIntoExactlyTheContractExample() throws Exception {
        // src/test/resources/records/on_status-accepted.json: B's on_status received by A.
        AuditRecord record = records("/records/on_status-accepted.json").get(0);

        CloudEventMessage event = convert("hmis-a.example.org", record);

        JsonNode expected = json.readTree(Files.readString(EXAMPLE));
        assertThat((JsonNode) json.valueToTree(event)).isEqualTo(expected);
        assertThat(json.writeValueAsString(event)).isEqualTo(json.writeValueAsString(expected));
    }

    @Test
    void namesEachEventByActionMessageDirectionAndOutcome() {
        // A confirm and its on_confirm share the message id, so the action keeps their ids apart.
        String confirm = "{\"context\":{\"action\":\"confirm\",\"messageId\":\"m-1\",\"bapId\":\"a\",\"bppId\":\"b\"}}";
        String onConfirm = confirm.replace("\"confirm\"", "\"on_confirm\"");

        assertThat(convert("a", record(confirm, 200, "a", "b")).id()).isEqualTo("confirm/m-1/SENT/ACK");
        assertThat(convert("a", record(onConfirm, 200, "b", "a")).id()).isEqualTo("on_confirm/m-1/RECEIVED/ACK");
        assertThat(convert("a", record(confirm, 503, "a", "b")).id()).isEqualTo("confirm/m-1/SENT/NO_RESPONSE");
    }

    @Test
    void setsOnlyThePropertiesOfSection5() {
        CloudEventMessage event = convert("trial-a.example.org", records("/otlp/export-confirm.json").get(0));

        JsonNode node = json.valueToTree(event);

        assertThat(node.propertyNames()).containsExactly("specversion", "id", "source", "type", "subject", "time",
                "datacontenttype", "correlationid", "data");
        assertThat(event.source()).isEqualTo("trial-a.example.org");
        assertThat(event.type()).isEqualTo("network.sygnal.handoff.confirm");
        assertThat(event.subject()).isEqualTo(node.path("data").path("referralId").asString());
        assertThat(event.time()).isEqualTo(node.path("data").path("observedAt").asString());
        assertThat(event.correlationid()).isEqualTo(node.path("data").path("transactionId").asString());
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
