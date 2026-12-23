package org.openphc.cce.edge.converter.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.openphc.cce.edge.converter.filter.RecordFilterTest.properties;
import static org.openphc.cce.edge.converter.filter.RecordFilterTest.records;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openphc.cce.common.event.CloudEventMessage;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.converter.delivery.CloudEventValidator;
import org.openphc.cce.edge.converter.delivery.MatcherDeliveryTest;
import org.openphc.cce.edge.converter.event.CloudEventBuilder;
import org.openphc.cce.edge.converter.event.HandoffEventBuilder;
import org.openphc.cce.edge.converter.export.ExportHandler.Outcome;
import org.openphc.cce.edge.converter.filter.RecordFilter;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.edge.converter.record.AuditRecord;
import org.openphc.cce.matcher.service.FacilityService;
import org.openphc.cce.matcher.service.MatcherEngine;
import tools.jackson.databind.json.JsonMapper;

/**
 * An export from end to end, on the records ONIX v1.9.4 sent, with the matcher mocked: each hand-off
 * reaches the matcher as its CloudEvent, in the order of the records.
 */
class ExportCoordinatorTest {

    private static final String A = "trial-a.example.org";

    private final JsonMapper json = JsonMapper.builder().build();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MatcherEngine matcher = mock(MatcherEngine.class);
    private final ExportCoordinator coordinator = coordinator();

    private ExportCoordinator coordinator() {
        EdgeProperties properties = properties(A, List.of("confirm", "on_confirm", "on_status", "on_update", "cancel"));
        ConverterMetrics metrics = new ConverterMetrics(registry);
        return new ExportCoordinator(new RecordFilter(json, metrics, properties), new HandoffEventBuilder(properties),
                new CloudEventBuilder(json), MatcherDeliveryTest.delivery(new CloudEventValidator(),
                        mock(FacilityService.class), matcher, metrics, 3, Duration.ofMillis(1)), metrics);
    }

    @Test
    void handsAnEventForEachHandoffOfTheExportToTheMatcherInOrder() {
        // Six records: an on_status A sent, a refused on_confirm A received, a Sygnal flag, three answers.
        Outcome outcome = coordinator.handle(records("/otlp/export-mixed.json"));

        assertThat(outcome).isEqualTo(Outcome.ACCEPTED);
        ArgumentCaptor<CloudEventMessage> events = ArgumentCaptor.forClass(CloudEventMessage.class);
        verify(matcher, org.mockito.Mockito.times(2)).processInboundEvent(events.capture());
        // An id is <action>/<messageId>/<direction>/<outcome>.
        assertThat(events.getAllValues()).extracting(e -> e.getId().replaceAll("/[^/]+/", "/"))
                .containsExactly("on_status/SENT/ACK", "on_confirm/RECEIVED/NACK");
        assertThat(events.getAllValues()).allSatisfy(e -> assertThat(e.getSource()).isEqualTo(A));
        assertThat(registry.get("cce.edge.converter.export").timer().count()).isEqualTo(1);
    }

    @Test
    void acceptsAnExportWithNothingToHandOver() {
        List<AuditRecord> answersOnly = records("/otlp/export-mixed.json").stream()
                .filter(r -> !r.isRequest()).toList();

        assertThat(coordinator.handle(answersOnly)).isEqualTo(Outcome.ACCEPTED);
        verify(matcher, never()).processInboundEvent(any());
    }
}
