package org.openphc.cce.converter.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.EnumMap;
import java.util.Map;
import org.openphc.cce.converter.deadletter.DeadLetterWriter.Reason;
import org.openphc.cce.converter.delivery.DeliveryPolicy.FailureKind;
import org.openphc.cce.converter.filter.SkipReason;
import org.springframework.stereotype.Component;

/**
 * The converter's metrics (section 9). Prometheus names a counter {@code beckn_cce_converter_<name>_total}
 * and the export timer {@code beckn_cce_converter_export_seconds}. Every tag value known in advance is
 * registered at start, so that each shows {@code 0} before it first happens.
 */
@Component
public class ConverterMetrics {

    static final String RECORDS_RECEIVED = "beckn.cce.converter.records.received";
    static final String RECORDS_SKIPPED = "beckn.cce.converter.records.skipped";
    static final String EVENTS_DELIVERED = "beckn.cce.converter.events.delivered";
    static final String DEAD_LETTERS = "beckn.cce.converter.dead.letters";
    static final String DELIVERY_FAILURES = "beckn.cce.converter.delivery.failures";
    static final String EXPORT = "beckn.cce.converter.export";

    private final MeterRegistry registry;
    private final Counter received;
    private final Map<SkipReason, Counter> skipped = new EnumMap<>(SkipReason.class);
    private final Map<Reason, Counter> deadLetters = new EnumMap<>(Reason.class);
    private final Map<FailureKind, Counter> failures = new EnumMap<>(FailureKind.class);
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
        for (Reason reason : Reason.values()) {
            deadLetters.put(reason, Counter.builder(DEAD_LETTERS)
                    .description("Events written to the dead-letter file, by reason (CR-15)")
                    .tag("reason", reason.name())
                    .register(registry));
        }
        for (FailureKind kind : FailureKind.values()) {
            failures.put(kind, Counter.builder(DELIVERY_FAILURES)
                    .description("Failed posts to the edge, by kind (CR-14)")
                    .tag("kind", kind.tag())
                    .register(registry));
        }
        export = Timer.builder(EXPORT).description("Time to handle one export").register(registry);
    }

    public void recordReceived() {
        received.increment();
    }

    public void recordSkipped(SkipReason reason) {
        skipped.get(reason).increment();
    }

    /** An event the edge accepted, by its hand-off action. */
    public void eventDelivered(String action) {
        Counter.builder(EVENTS_DELIVERED)
                .description("Events accepted by the edge")
                .tag("action", action == null ? "unknown" : action)
                .register(registry)
                .increment();
    }

    public void deadLetter(Reason reason) {
        deadLetters.get(reason).increment();
    }

    public void deliveryFailure(FailureKind kind) {
        failures.get(kind).increment();
    }

    public Timer.Sample startExport() {
        return Timer.start(registry);
    }

    public void stopExport(Timer.Sample sample) {
        sample.stop(export);
    }
}
