package org.openphc.cce.converter.export;

import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.converter.delivery.ExportDelivery;
import org.openphc.cce.converter.event.CloudEventBuilder;
import org.openphc.cce.converter.event.CloudEventMessage;
import org.openphc.cce.converter.event.HandoffEventBuilder;
import org.openphc.cce.converter.filter.RecordFilter;
import org.openphc.cce.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.converter.metrics.ConverterMetrics;
import org.openphc.cce.converter.record.AuditRecord;
import org.springframework.stereotype.Component;

/**
 * Handles one export from end to end: each record through the rules of section 3.2, a CloudEvent for
 * each hand-off (sections 4 and 5), and the events to the edge (section 6). The export is answered when
 * delivery completes (CR-2), so ONIX holds the records until each event is accepted or dead-lettered.
 */
@Slf4j
@Component
public class ExportCoordinator implements ExportHandler {

    private final RecordFilter filter;
    private final HandoffEventBuilder handoffEvents;
    private final CloudEventBuilder cloudEvents;
    private final ExportDelivery delivery;
    private final ConverterMetrics metrics;

    public ExportCoordinator(RecordFilter filter, HandoffEventBuilder handoffEvents, CloudEventBuilder cloudEvents,
            ExportDelivery delivery, ConverterMetrics metrics) {
        this.filter = filter;
        this.handoffEvents = handoffEvents;
        this.cloudEvents = cloudEvents;
        this.delivery = delivery;
        this.metrics = metrics;
    }

    @Override
    public CompletionStage<Outcome> handle(List<AuditRecord> records) {
        Timer.Sample sample = metrics.startExport();
        List<CloudEventMessage> events = new ArrayList<>();
        for (AuditRecord record : records) {
            if (filter.apply(record) instanceof Handoff handoff) {
                events.add(cloudEvents.build(handoffEvents.build(handoff)));
            }
        }
        log.debug("Export of {} records: {} events to post", records.size(), events.size());
        CompletableFuture<Outcome> outcome = events.isEmpty()
                ? CompletableFuture.completedFuture(Outcome.ACCEPTED)
                : delivery.deliver(events);
        return outcome.whenComplete((done, error) -> metrics.stopExport(sample));
    }
}
