package org.openphc.cce.edge.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.validation.FieldError;

/**
 * The edge's own keys (cce-edge-service.md section 4) and the converter's (beckn-cce-converter.md
 * section 8): the defaults, and no start without the participant id or the ONIX caller's address, or
 * with an invalid value.
 */
class EdgePropertiesTest {

    private static final String PARTICIPANT = "cce.edge.participantId=hmis-a.example.org";
    private static final String ONIX = "cce.edge.onixCallerUrl=http://onix:8080/sygnal/caller";

    @EnableConfigurationProperties(EdgeProperties.class)
    static class Binding {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test
    void hasTheDefaults() {
        runner.withPropertyValues(PARTICIPANT, ONIX).run(context -> {
            assertThat(context).hasNotFailed();
            EdgeProperties properties = context.getBean(EdgeProperties.class);

            assertThat(properties.participantId()).isEqualTo("hmis-a.example.org");
            assertThat(properties.onixCallerUrl()).isEqualTo("http://onix:8080/sygnal/caller");
            assertThat(properties.onix().callTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.converter().otlpPort()).isEqualTo(4317);
            assertThat(properties.converter().handoffActions())
                    .containsExactly("confirm", "on_confirm", "on_status", "on_update", "cancel");
            assertThat(properties.converter().maxAttempts()).isEqualTo(5);
            assertThat(properties.converter().initialBackoff()).isEqualTo(Duration.ofMillis(500));
        });
    }

    @Test
    void refusesToStartWithoutAParticipantOrAnOnixCaller() {
        runner.run(context -> assertRefused(context, "cce.edge.participantId", "cce.edge.onixCallerUrl"));
        runner.withPropertyValues(PARTICIPANT).run(context -> assertRefused(context, "cce.edge.onixCallerUrl"));
        runner.withPropertyValues(ONIX).run(context -> assertRefused(context, "cce.edge.participantId"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "cce.edge.participantId=                     | cce.edge.participantId",
            "cce.edge.onixCallerUrl=                     | cce.edge.onixCallerUrl",
            "cce.edge.onix.callTimeout=0s                | cce.edge.onix.callTimeout",
            "cce.edge.converter.otlpPort=-1              | cce.edge.converter.otlpPort",
            "cce.edge.converter.otlpPort=65536           | cce.edge.converter.otlpPort",
            "cce.edge.converter.handoffActions=          | cce.edge.converter.handoffActions",
            "cce.edge.converter.maxAttempts=0            | cce.edge.converter.maxAttempts",
            "cce.edge.converter.initialBackoff=0s        | cce.edge.converter.initialBackoff"})
    void refusesToStartWithAnInvalidValue(String setting, String key) {
        runner.withPropertyValues(PARTICIPANT, ONIX, setting.strip()).run(context -> assertRefused(context, key));
    }

    /**
     * application.yml takes the participant id and the ONIX caller's address from
     * CCE_EDGE_PARTICIPANT_ID and CCE_EDGE_ONIX_CALLER_URL. Unset, each is empty and refused, rather
     * than the placeholder's own text taken as its value.
     */
    @Test
    void takesTheRequiredKeysFromTheEnvironmentOnly() {
        ApplicationContextRunner withApplicationYml = runner.withInitializer(new ConfigDataApplicationContextInitializer());

        withApplicationYml.run(context -> assertRefused(context, "cce.edge.participantId", "cce.edge.onixCallerUrl"));
        withApplicationYml.withSystemProperties("CCE_EDGE_PARTICIPANT_ID=hmis-b.example.org",
                "CCE_EDGE_ONIX_CALLER_URL=http://onix-b:8080/sygnal/caller").run(context -> {
            assertThat(context).hasNotFailed();
            EdgeProperties properties = context.getBean(EdgeProperties.class);
            assertThat(properties.participantId()).isEqualTo("hmis-b.example.org");
            assertThat(properties.onixCallerUrl()).isEqualTo("http://onix-b:8080/sygnal/caller");
        });
    }

    private static void assertRefused(AssertableApplicationContext context, String... keys) {
        assertThat(context).hasFailed();
        Throwable failure = context.getStartupFailure();
        while (failure != null && !(failure instanceof BindValidationException)) {
            failure = failure.getCause();
        }
        assertThat(failure).as("a validation failure of the configuration").isNotNull();
        // The error names the field from the prefix, cce.edge.
        List<String> fields = ((BindValidationException) failure).getValidationErrors().getAllErrors().stream()
                .map(error -> "cce.edge." + ((FieldError) error).getField())
                .distinct()
                .toList();
        assertThat(fields).containsExactlyInAnyOrder(keys);
    }
}
