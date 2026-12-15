package org.openphc.cce.edge.kafka;

import io.micrometer.core.instrument.MeterRegistry;
import org.openphc.cce.common.event.IntelligenceTriggerEvent;
import org.openphc.cce.common.kafka.IntelligenceTriggerProducer;
import org.openphc.cce.common.kafka.KafkaTopicProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The intelligence trigger producer of an edge with no Kafka broker (C-12, D-5).
 *
 * <p>{@code IntelligenceActionEvaluator}, in the matcher and in the SLA service, still calls the
 * producer. The referral plans declare no intelligence actions, so in practice it is never called.
 * If it is, the event is not sent: {@link #publishAndConfirm} reports {@code false}, which the
 * caller records as unpublished, as it would a send that Kafka did not acknowledge.
 *
 * <p>Not a {@code @Component}: {@code CceEdgeApplication} declares it in place of the producer it
 * leaves out of the scan.
 */
public class NoKafkaIntelligenceTriggerProducer extends IntelligenceTriggerProducer {

    private static final Logger log = LoggerFactory.getLogger(NoKafkaIntelligenceTriggerProducer.class);

    public NoKafkaIntelligenceTriggerProducer(KafkaTopicProperties topicProperties, MeterRegistry meterRegistry) {
        // No KafkaTemplate, and nothing to wait for.
        super(null, topicProperties, meterRegistry, 0);
    }

    /** Sends nothing. Logs ids only, never the event's content (R-27). */
    @Override
    public boolean publishAndConfirm(IntelligenceTriggerEvent event) {
        log.warn("Intelligence trigger not published: the edge has no Kafka broker. id={}, intelligenceEventId={}",
                event.getId(), event.getIntelligenceEventId());
        return false;
    }
}
