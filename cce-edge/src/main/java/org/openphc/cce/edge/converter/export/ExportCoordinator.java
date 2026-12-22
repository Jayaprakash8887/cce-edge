package org.openphc.cce.edge.converter.export;

import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.common.event.CloudEventMessage;
import org.openphc.cce.edge.converter.delivery.MatcherDelivery;
import org.openphc.cce.edge.converter.event.CloudEventBuilder;
import org.openphc.cce.edge.converter.event.HandoffEventBuilder;
import org.openphc.cce.edge.converter.filter.RecordFilter;
import org.openphc.cce.edge.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.edge.converter.record.AuditRecord;
import org.springframework.stereotype.Component;

/**
 * Handles one export from end to end: each record through the rules of section 3.2, a CloudEvent for
 * each hand-off (sections 4 and 5), and the events to the matcher (section 6). The export is answered
 * when the matcher has taken every event (CR-2), so ONIX holds the records until then.
 */
@Slf4j
@Component
public class ExportCoordinator implements ExportHandler {

    private final RecordFilter filter;
    private final HandoffEventBuilder handoffEvents;
    private final CloudEventBuilder cloudEvents;
    private final MatcherDelivery delivery;
    private final ConverterMetrics metrics;

    public ExportCoordinator(RecordFilter filter, HandoffEventBuilder handoffEvents, CloudEventBuilder cloudEvents,
            MatcherDelivery delivery, ConverterMetrics metrics) {
        this.filter = filter;
        this.handoffEvents = handoffEvents;
        this.cloudEvents = cloudEvents;
        this.delivery = delivery;
        this.metrics = metrics;
    }

    @Override
    public Outcome handle(List<AuditRecord> records) {
        Timer.Sample sample = metrics.startExport();
        try {
            List<CloudEventMessage> events = new ArrayList<>();
            for (AuditRecord record : records) {
                if (filter.apply(record) instanceof Handoff handoff) {
                    events.add(cloudEvents.build(handoffEvents.build(handoff)));
                }
            }
            log.debug("Export of {} records: {} events for the matcher", records.size(), events.size());
            return events.isEmpty() ? Outcome.ACCEPTED : delivery.deliver(events);
        } finally {
            metrics.stopExport(sample);
        }
    }
}
