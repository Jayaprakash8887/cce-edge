package org.openphc.cce.converter.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openphc.cce.converter.filter.RecordFilterTest.properties;
import static org.openphc.cce.converter.filter.RecordFilterTest.records;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openphc.cce.converter.config.ConverterProperties;
import org.openphc.cce.converter.deadletter.DeadLetterWriter;
import org.openphc.cce.converter.delivery.ExportDelivery;
import org.openphc.cce.converter.delivery.ExportDeliveryTest;
import org.openphc.cce.converter.delivery.ExportDeliveryTest.MockEdge;
import org.openphc.cce.converter.event.CloudEventBuilder;
import org.openphc.cce.converter.event.HandoffEventBuilder;
import org.openphc.cce.converter.export.ExportHandler.Outcome;
import org.openphc.cce.converter.filter.RecordFilter;
import org.openphc.cce.converter.health.EdgeReachabilityHealthIndicator;
import org.openphc.cce.converter.metrics.ConverterMetrics;
import org.openphc.cce.converter.record.AuditRecord;
import tools.jackson.databind.json.JsonMapper;

/**
 * An export from end to end, on the records ONIX v1.9.4 sent, against a mock edge: the export is
 * answered only after delivery (CR-2), and one failed export does not affect another.
 */
class ExportCoordinatorTest {

    private static final String A = "trial-a.example.org";

    @TempDir
    Path deadLetterDir;

    private final JsonMapper json = JsonMapper.builder().build();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private MockEdge edge;
    private ExportCoordinator coordinator;

    @BeforeEach
    void start() {
        edge = new MockEdge();
        ConverterProperties properties = properties(A, List.of("confirm", "on_confirm", "on_status", "on_update",
                "cancel"));
        ConverterMetrics metrics = new ConverterMetrics(registry);
        ExportDelivery delivery = ExportDeliveryTest.delivery(edge.url(), "test-key", Duration.ofMillis(500), 3,
                Duration.ofMillis(20), new DeadLetterWriter(deadLetterDir, json, Clock.systemUTC()), json, metrics,
                new EdgeReachabilityHealthIndicator());
        coordinator = new ExportCoordinator(new RecordFilter(json, metrics, properties),
                new HandoffEventBuilder(properties), new CloudEventBuilder(json), delivery, metrics);
    }

    @AfterEach
    void stop() {
        edge.stop();
    }

    @Test
    void postsAnEventForEachHandoffOfTheExport() throws Exception {
        // Six records: an on_status A sent, a refused on_confirm A received, a Sygnal flag, three answers.
        Outcome outcome = handle(records("/otlp/export-mixed.json")).get(5, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.ACCEPTED);
        // An id is <action>/<messageId>/<direction>/<outcome>.
        assertThat(edge.ids()).extracting(id -> id.replaceAll("/[^/]+/", "/"))
                .containsExactlyInAnyOrder("on_status/SENT/ACK", "on_confirm/RECEIVED/NACK");
        assertThat(edge.requests()).allSatisfy(r -> assertThat(r.body().path("source").asString()).isEqualTo(A));
        assertThat(registry.get("beckn.cce.converter.export").timer().count()).isEqualTo(1);
    }

    @Test
    void answersTheExportOnlyAfterTheEdgeAnswered() throws Exception {
        CountDownLatch released = new CountDownLatch(1);
        edge.answer(id -> {
            ExportDeliveryTest.await(released);
            return MockEdge.Reply.status(202);
        });

        CompletableFuture<Outcome> outcome = handle(records("/otlp/export-confirm.json"));

        ExportDeliveryTest.waitFor(() -> edge.requests().size() == 1);
        Thread.sleep(100);
        assertThat(outcome).isNotDone();
        released.countDown();
        assertThat(outcome.get(5, TimeUnit.SECONDS)).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    void acceptsAnExportWithNothingToPostAtOnce() throws Exception {
        List<AuditRecord> answersOnly = records("/otlp/export-mixed.json").stream()
                .filter(r -> !r.isRequest()).toList();

        assertThat(handle(answersOnly).get(1, TimeUnit.SECONDS)).isEqualTo(Outcome.ACCEPTED);
        assertThat(edge.requests()).isEmpty();
    }

    @Test
    void oneFailedExportDoesNotAffectAnother() throws Exception {
        // The edge refuses the key for the confirm export's event only.
        edge.answer(id -> MockEdge.Reply.status(id.startsWith("confirm/") ? 401 : 202));

        CompletableFuture<Outcome> confirm = handle(records("/otlp/export-confirm.json"));
        CompletableFuture<Outcome> mixed = handle(records("/otlp/export-mixed.json"));

        assertThat(confirm.get(5, TimeUnit.SECONDS)).isEqualTo(Outcome.RETRYABLE_FAILURE);
        assertThat(mixed.get(5, TimeUnit.SECONDS)).isEqualTo(Outcome.ACCEPTED);
    }

    private CompletableFuture<Outcome> handle(List<AuditRecord> records) {
        return coordinator.handle(records).toCompletableFuture();
    }
}
