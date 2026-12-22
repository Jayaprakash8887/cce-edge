package org.openphc.cce.edge.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The edge's own keys, {@code cce.edge.*} (cce-edge-service.md section 4). Each key is added with the
 * code that reads it.
 *
 * <p>The edge does not start without the participant id or the ONIX caller's address: binding fails,
 * and the message names the key. application.yml gives each an empty default, so that an unset
 * variable is refused rather than taken as the placeholder's own text.
 *
 * @param participantId the subscriber id of the facility this installation serves, the same for
 *                      Beckn and Sygnal (D-24). One per installation (D-31)
 * @param onixCallerUrl the Sygnal caller module of the installation's ONIX, which the edge's Sygnal
 *                      messages are posted to (C-15)
 */
@ConfigurationProperties(prefix = "cce.edge")
@Validated
public record EdgeProperties(
        @NotBlank String participantId,
        @NotBlank String onixCallerUrl,
        @DefaultValue @Valid Onix onix,
        @DefaultValue @Valid Converter converter) {

    /** Calls to the installation's ONIX (C-15). */
    public record Onix(
            /** The wait for a connection and for ONIX's answer to a Sygnal message. */
            @DefaultValue("PT10S") @NotNull @DurationMin(millis = 1) Duration callTimeout) {
    }

    /** The audit converter (docs/beckn-cce-converter.md section 8). */
    public record Converter(
            /** The OTLP gRPC listener, for the installation's ONIX only (CR-1). {@code 0} picks a free port. */
            @DefaultValue("4317") @Min(0) @Max(65535) int otlpPort,
            /** CR-6: the Beckn actions that are referral hand-offs. */
            @DefaultValue({"confirm", "on_confirm", "on_status", "on_update", "cancel"})
            @NotEmpty List<@NotBlank String> handoffActions,
            /** CR-14: attempts per event, the first included. */
            @DefaultValue("5") @Min(1) int maxAttempts,
            /** CR-14: the wait before the second attempt; it doubles with each attempt after that. */
            @DefaultValue("PT0.5S") @NotNull @DurationMin(millis = 1) Duration initialBackoff) {
    }
}
