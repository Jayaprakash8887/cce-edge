package org.openphc.cce.converter.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import org.openphc.cce.converter.filter.SkipReason;
import org.springframework.stereotype.Component;

/**
 * The converter's metrics (section 9). Prometheus names them {@code beckn_cce_converter_<name>_total}.
 * Every skip reason is registered at start, so that each shows {@code 0} before its first skip.
 */
@Component
public class ConverterMetrics {

    static final String RECORDS_RECEIVED = "beckn.cce.converter.records.received";
    static final String RECORDS_SKIPPED = "beckn.cce.converter.records.skipped";

    private final Counter received;
    private final Map<SkipReason, Counter> skipped = new EnumMap<>(SkipReason.class);

    public ConverterMetrics(MeterRegistry registry) {
        received = Counter.builder(RECORDS_RECEIVED)
                .description("Records received")
                .register(registry);
        for (SkipReason reason : SkipReason.values()) {
            skipped.put(reason, Counter.builder(RECORDS_SKIPPED)
                    .description("Records skipped, by reason (CR-12)")
                    .tag("reason", reason.name())
                    .register(registry));
        }
    }

    public void recordReceived() {
        received.increment();
    }

    public void recordSkipped(SkipReason reason) {
        skipped.get(reason).increment();
    }
}
