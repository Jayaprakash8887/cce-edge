package org.openphc.cce.converter.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.validation.FieldError;

/** docs/beckn-cce-converter.md section 8: the defaults, and no start without the required keys. */
class ConverterPropertiesTest {

    private static final String PARTICIPANT = "converter.participants[0].participantId=hmis-a.example.org";
    private static final String API_KEY = "edge.apiKey=a-key";

    @EnableConfigurationProperties(ConverterProperties.class)
    static class Binding {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test
    void hasTheDefaultsOfSection8() {
        runner.withPropertyValues(PARTICIPANT, API_KEY).run(context -> {
            assertThat(context).hasNotFailed();
            ConverterProperties properties = context.getBean(ConverterProperties.class);

            assertThat(properties.converter().otlp().grpcPort()).isEqualTo(4317);
            assertThat(properties.converter().otlp().httpPort()).isEqualTo(4318);
            assertThat(properties.converter().scopeName()).isEqualTo("Beckn_ONIX");
            assertThat(properties.converter().handoffActions())
                    .containsExactly("confirm", "on_confirm", "on_status", "on_update", "cancel");
            assertThat(properties.converter().participants())
                    .containsExactly(new ConverterProperties.Participant("hmis-a.example.org"));

            assertThat(properties.edge().url()).isEqualTo("http://cce-edge:8090/edge/v1/events");
            assertThat(properties.edge().apiKey()).isEqualTo("a-key");
            assertThat(properties.edge().timeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.edge().lanes()).isEqualTo(8);
            assertThat(properties.edge().maxAttempts()).isEqualTo(5);
            assertThat(properties.edge().initialBackoff()).isEqualTo(Duration.ofMillis(500));
            assertThat(properties.edge().deadLetterDir()).isEqualTo(Path.of("/var/lib/beckn-cce-converter/dead-letter"));
        });
    }

    @Test
    void refusesToStartWithoutAParticipant() {
        runner.withPropertyValues(API_KEY).run(context -> assertRefused(context, "converter.participants"));
    }

    @Test
    void refusesToStartWithoutAKey() {
        runner.withPropertyValues(PARTICIPANT).run(context -> assertRefused(context, "edge.apiKey"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "edge.url=                                   | edge.url",
            "edge.url=cce-edge:8090/edge/v1/events       | edge.url",
            "converter.participants[0].participantId=    | converter.participants[0].participantId",
            "edge.lanes=0                                | edge.lanes",
            "edge.maxAttempts=0                          | edge.maxAttempts",
            "edge.timeout=0s                             | edge.timeout",
            "converter.otlp.grpcPort=0                   | converter.otlp.grpcPort",
            "converter.otlp.httpPort=-1                  | converter.otlp.httpPort"})
    void refusesToStartWithAnInvalidValue(String setting, String key) {
        runner.withPropertyValues(PARTICIPANT, API_KEY, setting.strip()).run(context -> assertRefused(context, key));
    }

    /** application.yml takes the key from EDGE_API_KEY. Unset, the key is empty and refused. */
    @Test
    void takesTheKeyFromTheEnvironmentOnly() {
        ApplicationContextRunner withApplicationYml = runner
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(PARTICIPANT);

        withApplicationYml.run(context -> assertRefused(context, "edge.apiKey"));
        withApplicationYml.withSystemProperties("EDGE_API_KEY=from-the-environment").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ConverterProperties.class).edge().apiKey()).isEqualTo("from-the-environment");
        });
    }

    private static void assertRefused(AssertableApplicationContext context, String key) {
        assertThat(context).hasFailed();
        Throwable failure = context.getStartupFailure();
        while (failure != null && !(failure instanceof BindValidationException)) {
            failure = failure.getCause();
        }
        assertThat(failure).as("a validation failure of the configuration").isNotNull();
        List<String> fields = ((BindValidationException) failure).getValidationErrors().getAllErrors().stream()
                .map(error -> ((FieldError) error).getField())
                .distinct()
                .toList();
        assertThat(fields).containsExactly(key);
    }
}
