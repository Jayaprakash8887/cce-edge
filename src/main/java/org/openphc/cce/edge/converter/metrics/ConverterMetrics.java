package org.openphc.cce.edge.converter.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.EnumMap;
import java.util.Map;
import org.openphc.cce.edge.converter.filter.SkipReason;
import org.springframework.stereotype.Component;

/**
 * The converter's metrics (section 9). Prometheus names a counter {@code cce_edge_converter_<name>_total}
 * and the export timer {@code cce_edge_converter_export_seconds}. Every tag value known in advance is
 * registered at start, so that each shows {@code 0} before it first happens.
 */
@Component
public class ConverterMetrics {

    static final String RECORDS_RECEIVED = "cce.edge.converter.records.received";
    static final String RECORDS_SKIPPED = "cce.edge.converter.records.skipped";
    static final String EVENTS_PROCESSED = "cce.edge.converter.events.processed";
    static final String EVENTS_REFUSED = "cce.edge.converter.events.refused";
    static final String PROCESSING_FAILURES = "cce.edge.converter.processing.failures";
    static final String EXPORTS_FAILED = "cce.edge.converter.exports.failed";
    static final String EXPORT = "cce.edge.converter.export";

    /** Why an event was refused and skipped (CR-14). */
    public enum Refusal {
        /** It fails a check of the matcher's entry point. */
        INVALID,
        /** Processing it kept failing, and the database was available. */
        FAILED
    }

    private final MeterRegistry registry;
    private final Counter received;
    private final Map<SkipReason, Counter> skipped = new EnumMap<>(SkipReason.class);
    private final Map<Refusal, Counter> refused = new EnumMap<>(Refusal.class);
    private final Counter unavailable;
    private final Counter failed;
    private final Counter exportsFailed;
    private final Timer export;

    public ConverterMetrics(MeterRegistry registry) {
        this.registry = registry;
        received = Counter.builder(RECORDS_RECEIVED).description("Records received").register(registry);
        for (SkipReason reason : SkipReason.values()) {
            skipped.put(reason, Counter.builder(RECORDS_SKIPPED)
                    .description("Records skipped, by reason (CR-12)")
                    .tag("reason", reason.name())
                    .register(registry));
        }
        for (Refusal reason : Refusal.values()) {
            refused.put(reason, Counter.builder(EVENTS_REFUSED)
                    .description("Events refused and skipped, by reason (CR-14)")
                    .tag("reason", reason.name())
                    .register(registry));
        }
        unavailable = processingFailures(registry, "unavailable");
        failed = processingFailures(registry, "failed");
        exportsFailed = Counter.builder(EXPORTS_FAILED)
                .description("Exports failed so that ONIX sends them again (CR-14)")
                .register(registry);
        export = Timer.builder(EXPORT).description("Time to handle one export").register(registry);
    }

    private static Counter processingFailures(MeterRegistry registry, String kind) {
        return Counter.builder(PROCESSING_FAILURES)
                .description("Failed attempts to process an event, by kind (CR-14)")
                .tag("kind", kind)
                .register(registry);
    }

    public void recordReceived() {
        received.increment();
    }

    public void recordSkipped(SkipReason reason) {
        skipped.get(reason).increment();
    }

    /** An event the matcher processed, matched or not, or a repeat, by its hand-off action. */
    public void eventProcessed(String action) {
        Counter.builder(EVENTS_PROCESSED)
                .description("Events processed by the matcher")
                .tag("action", action == null ? "unknown" : action)
                .register(registry)
                .increment();
    }

    public void eventRefused(Refusal reason) {
        refused.get(reason).increment();
    }

    /** One failed attempt; {@code unavailable} if the database was. */
    public void processingFailure(boolean databaseUnavailable) {
        (databaseUnavailable ? unavailable : failed).increment();
    }

    public void exportFailed() {
        exportsFailed.increment();
    }

    public Timer.Sample startExport() {
        return Timer.start(registry);
    }

    public void stopExport(Timer.Sample sample) {
        sample.stop(export);
    }
}
