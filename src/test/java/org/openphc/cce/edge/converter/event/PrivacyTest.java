package org.openphc.cce.edge.converter.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openphc.cce.edge.converter.filter.RecordFilterTest.properties;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openphc.cce.edge.converter.filter.RecordFilter;
import org.openphc.cce.edge.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.edge.converter.filter.RecordFilter.Result;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.edge.converter.record.AuditRecord;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * CR-11, and AT-9 at unit level: a record whose body carries patient data outside the field list of
 * section 4, as when ONIX exports a message in full. Neither the name nor the identifier reaches the
 * event, and neither appears in the logs, with the converter logging at DEBUG.
 */
@ExtendWith(OutputCaptureExtension.class)
class PrivacyTest {

    private static final String NAME = "Amina Wanjiru Otieno";
    private static final String IDENTIFIER = "KE-NHIF-48213577";
    private static final String A = "hmis-a.example.org";
    private static final String B = "hmis-b.example.org";

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<String> actions = List.of("confirm", "on_confirm", "on_status", "on_update", "cancel");
    private final RecordFilter filter =
            new RecordFilter(json, new ConverterMetrics(new SimpleMeterRegistry()), properties(A, actions));
    private final HandoffEventBuilder builder = new HandoffEventBuilder(properties(A, actions));
    private final CloudEventBuilder cloudEvents = new CloudEventBuilder(json);

    private final Logger converterLog = (Logger) LoggerFactory.getLogger("org.openphc.cce.edge.converter");
    private Level level;

    @BeforeEach
    void debug() {
        level = converterLog.getLevel();
        converterLog.setLevel(Level.DEBUG);
    }

    @AfterEach
    void restore() {
        converterLog.setLevel(level);
    }

    @Test
    void patientDataInTheBodyReachesNeitherTheEventNorTheLogs(CapturedOutput output) {
        String body = """
                {"context":{"action":"confirm","messageId":"m-1","transactionId":"t-1",
                  "bapId":"%1$s","bppId":"%2$s"},
                 "message":{"contract":{"id":"c-1","status":{"code":"ACTIVE"},
                   "contractAttributes":{"coordinationId":"r-1","lifecycleState":"ACTIVE",
                     "clinicalUrgencyTier":"ROUTINE","patientNote":"%3$s"},
                   "participants":[{"id":"p-1","descriptor":{"name":"%3$s"},
                     "participantAttributes":{"participantRole":"PATIENT",
                       "healthIds":[{"system":"NHIF","value":"%4$s"}]}}]}}}
                """.formatted(A, B, NAME, IDENTIFIER);

        Result result = filter.apply(new AuditRecord(body, Instant.EPOCH, "request", 200, A, B, "bap:" + A + ":onix",
                "4b2a19080706050403020100ffeeddccbbaa9988776655449f2c1d0b7a6e5f4c"));
        String event = json.writeValueAsString(cloudEvents.build(builder.build((Handoff) result)));

        assertThat(event).contains("\"referralId\":\"r-1\"").doesNotContain(NAME).doesNotContain(IDENTIFIER);
        assertThat(output.getAll()).doesNotContain(NAME).doesNotContain(IDENTIFIER);
    }

    @Test
    void patientDataInSkippedRecordsStaysOutOfTheLogs(CapturedOutput output) {
        String patient = "{\"name\":\"" + NAME + "\",\"id\":\"" + IDENTIFIER + "\"}";
        List<AuditRecord> skipped = List.of(
                // CR-3: the answer record.
                new AuditRecord(patient, Instant.EPOCH, "response", 200, A, B, "p", "c"),
                // CR-4: refused by ONIX, the body as it arrived, not even JSON.
                new AuditRecord("name=" + NAME + "&id=" + IDENTIFIER, Instant.EPOCH, "request", 400, B, A, "p", "c"),
                new AuditRecord("{\"broken\": \"" + NAME + "\", " + IDENTIFIER, Instant.EPOCH, "request", 400, B, A,
                        "p", "c"),
                // CR-6 and CR-7.
                new AuditRecord("{\"context\":{\"action\":\"select\"},\"p\":" + patient + "}", Instant.EPOCH, "request",
                        200, A, B, "p", "c"),
                new AuditRecord("{\"context\":{\"action\":\"confirm\"},\"p\":" + patient + "}", Instant.EPOCH,
                        "request", 200, B, "c.example.org", "p", "c"));

        skipped.forEach(filter::apply);

        assertThat(output.getAll()).contains("Skipped NOT_A_REQUEST").contains("Skipped UNKNOWN_PARTICIPANT")
                .doesNotContain(NAME).doesNotContain(IDENTIFIER);
    }
}
