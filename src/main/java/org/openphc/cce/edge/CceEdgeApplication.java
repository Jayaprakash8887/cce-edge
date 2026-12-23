package org.openphc.cce.edge;

import io.micrometer.core.instrument.MeterRegistry;
import org.openphc.cce.common.kafka.IntelligenceTriggerProducer;
import org.openphc.cce.common.kafka.KafkaTopicProperties;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.kafka.NoKafkaIntelligenceTriggerProducer;
import org.openphc.cce.matcher.MatcherServiceApplication;
import org.openphc.cce.matcher.config.KafkaConfig;
import org.openphc.cce.matcher.kafka.consumer.InboundEventConsumer;
import org.openphc.cce.protocol.ProtocolServiceApplication;
import org.openphc.cce.sla.StepSlaServiceApplication;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The edge: cce-matcher-service, cce-step-sla-service and cce-protocol-service in one process, as
 * libraries, with no change to their code (D-1, C-1), and the audit converter, which hands each
 * referral hand-off from ONIX's audit records to the matcher in the same process (C-13).
 *
 * <p>Beans are named by their full class name. Each service has an {@code ObservabilityConfig}, and
 * the matcher and the protocol service both have a {@code ProtocolDefinitionService}, a
 * {@code ProtocolDefinitionRepository} and a {@code TriggerIndexRepository}; short names would clash.
 *
 * <p>The scan leaves out the services' own application classes, which would bring their own scans,
 * and the only classes that use Kafka (C-12). They are named by class literal, so a misspelt name
 * fails the build instead of quietly starting a Kafka consumer.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableScheduling
@EnableConfigurationProperties(EdgeProperties.class)
@EntityScan("org.openphc.cce")
@EnableJpaRepositories(
        basePackages = "org.openphc.cce",
        nameGenerator = FullyQualifiedAnnotationBeanNameGenerator.class)
@ComponentScan(
        basePackages = "org.openphc.cce",
        nameGenerator = FullyQualifiedAnnotationBeanNameGenerator.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = {
                MatcherServiceApplication.class,
                StepSlaServiceApplication.class,
                ProtocolServiceApplication.class,
                InboundEventConsumer.class,
                KafkaConfig.class,
                IntelligenceTriggerProducer.class}))
public class CceEdgeApplication {

    public static void main(String[] args) {
        SpringApplication.run(CceEdgeApplication.class, args);
    }

    /** Takes the place of the producer left out of the scan, which needs a {@code KafkaTemplate} (C-12). */
    @Bean
    NoKafkaIntelligenceTriggerProducer intelligenceTriggerProducer(
            KafkaTopicProperties topicProperties, MeterRegistry meterRegistry) {
        return new NoKafkaIntelligenceTriggerProducer(topicProperties, meterRegistry);
    }
}
