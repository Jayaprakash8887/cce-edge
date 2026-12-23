package org.openphc.cce.edge.sygnal;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.openphc.cce.edge.sygnal.listener.OnFlagHandler;
import org.openphc.cce.edge.sygnal.outbox.SygnalOutbox.FailureReason;
import org.openphc.cce.edge.sygnal.registry.RegistryClient;
import org.springframework.stereotype.Component;

/**
 * The Sygnal exchange's metrics (cce-edge-service.md section 9). Prometheus adds {@code _total} to
 * each counter's name.
 */
@Component
public class SygnalMetrics {

    static final String OUTBOX_PENDING = "cce.edge.outbox.pending";
    static final String OUTBOX_FAILED = "cce.edge.outbox.failed";
    static final String REGISTRY_LOOKUPS = "cce.edge.registry.lookups";
    static final String DEVIATIONS_REPORTED = "cce.edge.deviations.reported";
    static final String DEVIATIONS_ESCALATED = "cce.edge.deviations.escalated";
    static final String DEVIATIONS_WITHHELD = "cce.edge.deviations.withheld";
    static final String ON_FLAG_RECEIVED = "cce.edge.on_flag.received";

    /** Why the notifier sent nothing for an OVERDUE or MISSED row (sygnal-exchange.md section 2.1). */
    public enum Withheld {
        /** The step has no deadline in the plan. */
        NO_DEADLINE,
        /** The referral has ended: one of its terminal steps is completed. */
        REFERRAL_ENDED
    }

    private final AtomicLong pending = new AtomicLong();
    private final Map<FailureReason, Counter> failed = new EnumMap<>(FailureReason.class);
    private final Map<RegistryClient.Result, Counter> lookups = new EnumMap<>(RegistryClient.Result.class);
    private final Map<Withheld, Counter> withheld = new EnumMap<>(Withheld.class);
    private final Map<OnFlagHandler.Result, Counter> onFlags = new EnumMap<>(OnFlagHandler.Result.class);
    private final Counter escalated;
    private final MeterRegistry registry;

    public SygnalMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder(OUTBOX_PENDING, pending, AtomicLong::get)
                .description("Flags waiting to be sent, as the outbox sender last counted them")
                .register(registry);
        for (FailureReason reason : FailureReason.values()) {
            failed.put(reason, Counter.builder(OUTBOX_FAILED).tag("reason", reason.name())
                    .description("Flags that will not be sent").register(registry));
        }
        for (RegistryClient.Result result : RegistryClient.Result.values()) {
            lookups.put(result, Counter.builder(REGISTRY_LOOKUPS).tag("result", result.tag())
                    .description("Receivers looked up in the network's registry").register(registry));
        }
        for (Withheld reason : Withheld.values()) {
            withheld.put(reason, Counter.builder(DEVIATIONS_WITHHELD).tag("reason", reason.name())
                    .description("Breaches the notifier sent nothing for").register(registry));
        }
        for (OnFlagHandler.Result result : OnFlagHandler.Result.values()) {
            onFlags.put(result, Counter.builder(ON_FLAG_RECEIVED).tag("result", result.name())
                    .description("on_flag answers received, by the edge's answer").register(registry));
        }
        escalated = Counter.builder(DEVIATIONS_ESCALATED)
                .description("Deviations sent to Case Management").register(registry);
    }

    /** A deviation raised and flagged to the counter-party. Its type and severity come from the plan. */
    public void deviationReported(String type, String severity) {
        Counter.builder(DEVIATIONS_REPORTED).tag("type", type).tag("severity", severity)
                .description("Deviations raised and flagged to the counter-party").register(registry).increment();
    }

    public void deviationEscalated() {
        escalated.increment();
    }

    public void deviationWithheld(Withheld reason) {
        withheld.get(reason).increment();
    }

    public void outboxPending(long rows) {
        pending.set(rows);
    }

    public void outboxFailed(FailureReason reason) {
        failed.get(reason).increment();
    }

    public void registryLookup(RegistryClient.Result result) {
        lookups.get(result).increment();
    }

    public void onFlagReceived(OnFlagHandler.Result result) {
        onFlags.get(result).increment();
    }
}
