package org.openphc.cce.converter.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Every key of docs/beckn-cce-converter.md section 8, with its default. Bound from the root, because
 * the keys sit under two prefixes, {@code converter.*} and {@code edge.*}.
 *
 * <p>The converter does not start without at least one participant, an edge URL and a key: binding
 * fails, and the message names the key.
 */
@ConfigurationProperties
@Validated
public record ConverterProperties(
        @DefaultValue @Valid Converter converter,
        @DefaultValue @Valid Edge edge) {

    public record Converter(
            @DefaultValue @Valid Otlp otlp,
            /** CR-4: the scope name that marks an audit record. */
            @DefaultValue("Beckn_ONIX") @NotBlank String scopeName,
            /** CR-6: the Beckn actions that are referral hand-offs. */
            @DefaultValue({"confirm", "on_confirm", "on_status", "on_update", "cancel"})
            @NotEmpty List<@NotBlank String> handoffActions,
            /** CR-7: the facilities this installation serves. Required. */
            @NotEmpty(message = "at least one participant is required") List<@Valid Participant> participants) {
    }

    public record Otlp(
            /** The OTLP gRPC listener. */
            @DefaultValue("4317") @Min(1) @Max(65535) int grpcPort,
            /** The OTLP/HTTP listener; 0 turns it off. */
            @DefaultValue("4318") @Min(0) @Max(65535) int httpPort) {
    }

    public record Participant(
            /** The facility's subscriber id, the same for Beckn and Sygnal (D-24). */
            @NotBlank String participantId) {
    }

    public record Edge(
            /** CR-13: where events are posted. */
            @DefaultValue("http://cce-edge:8090/edge/v1/events")
            @NotBlank @Pattern(regexp = "https?://\\S+", message = "must be an http or https URL") String url,
            /** CR-13: sent as X-API-Key. Required; from the environment. */
            @NotBlank String apiKey,
            /** CR-14: how long to wait for the edge's answer. */
            @DefaultValue("PT5S") @NotNull @DurationMin(millis = 1) Duration timeout,
            /** CR-13: the number of delivery lanes, that is the most posts in progress at once. */
            @DefaultValue("8") @Min(1) int lanes,
            /** CR-14: attempts per event, the first included. */
            @DefaultValue("5") @Min(1) int maxAttempts,
            /** CR-14: the wait before the second attempt; it grows with each attempt after that. */
            @DefaultValue("PT0.5S") @NotNull @DurationMin(millis = 1) Duration initialBackoff,
            /** CR-15: where dead letters are written. */
            @DefaultValue("/var/lib/beckn-cce-converter/dead-letter") @NotNull Path deadLetterDir) {
    }
}
