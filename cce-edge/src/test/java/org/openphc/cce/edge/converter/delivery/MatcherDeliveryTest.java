package org.openphc.cce.edge.converter.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.openphc.cce.common.event.CloudEventMessage;
import org.openphc.cce.edge.converter.export.ExportHandler.Outcome;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.matcher.service.FacilityService;
import org.openphc.cce.matcher.service.MatcherEngine;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.json.JsonMapper;

/** CR-13 and CR-14: each event to the matcher, in order, and what follows a failure. */
public class MatcherDeliveryTest {

    private static final int MAX_ATTEMPTS = 3;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FacilityService facilities = mock(FacilityService.class);
    private final MatcherEngine matcher = mock(MatcherEngine.class);
    private final MatcherDelivery delivery = delivery(new CloudEventValidator(), facilities, matcher,
            new ConverterMetrics(registry), MAX_ATTEMPTS, Duration.ofMillis(1));

    /** For tests in other packages. */
    public static MatcherDelivery delivery(CloudEventValidator validator, FacilityService facilities,
            MatcherEngine matcher, ConverterMetrics metrics, int maxAttempts, Duration initialBackoff) {
        return new MatcherDelivery(validator, facilities, matcher, metrics, maxAttempts, initialBackoff);
    }

    @Test
    void handsEachEventToTheMatcherInOrderAsTheKafkaConsumerDid() {
        CloudEventMessage first = event("confirm/m-1/SENT/ACK");
        CloudEventMessage second = event("on_confirm/m-1/RECEIVED/ACK");

        assertThat(delivery.deliver(List.of(first, second))).isEqualTo(Outcome.ACCEPTED);

        InOrder order = inOrder(facilities, matcher);
        order.verify(facilities).upsertFacility(first);
        order.verify(matcher).processInboundEvent(first);
        order.verify(facilities).upsertFacility(second);
        order.verify(matcher).processInboundEvent(second);
        assertThat(count("cce.edge.converter.events.processed", "action", "confirm")).isEqualTo(1);
        assertThat(count("cce.edge.converter.events.processed", "action", "on_confirm")).isEqualTo(1);
    }

    @Test
    void skipsAnInvalidEventAndGoesOn() {
        CloudEventMessage invalid = event("confirm/m-1/SENT/ACK");
        invalid.setTime(null);
        CloudEventMessage next = event("on_confirm/m-1/RECEIVED/ACK");

        assertThat(delivery.deliver(List.of(invalid, next))).isEqualTo(Outcome.ACCEPTED);

        verify(matcher, never()).processInboundEvent(invalid);
        verify(matcher).processInboundEvent(next);
        assertThat(count("cce.edge.converter.events.refused", "reason", "INVALID")).isEqualTo(1);
    }

    /** As when a second event of a new referral fails on the enrolment index (C-11). */
    @Test
    void retriesAFailedEventAndThenProcessesIt() {
        CloudEventMessage event = event("confirm/m-1/SENT/ACK");
        doThrow(new DataIntegrityViolationException("duplicate key")).doNothing()
                .when(matcher).processInboundEvent(event);

        assertThat(delivery.deliver(List.of(event))).isEqualTo(Outcome.ACCEPTED);

        verify(matcher, times(2)).processInboundEvent(event);
        assertThat(count("cce.edge.converter.processing.failures", "kind", "failed")).isEqualTo(1);
        assertThat(count("cce.edge.converter.events.processed", "action", "confirm")).isEqualTo(1);
    }

    @Test
    void failsTheExportWhenTheDatabaseStaysUnavailable() {
        CloudEventMessage first = event("confirm/m-1/SENT/ACK");
        CloudEventMessage next = event("on_confirm/m-1/RECEIVED/ACK");
        doThrow(new CannotCreateTransactionException("no connection")).when(matcher).processInboundEvent(first);

        assertThat(delivery.deliver(List.of(first, next))).isEqualTo(Outcome.RETRYABLE_FAILURE);

        verify(matcher, times(MAX_ATTEMPTS)).processInboundEvent(first);
        // ONIX sends the export again; the next event comes with it.
        verify(matcher, never()).processInboundEvent(next);
        assertThat(count("cce.edge.converter.processing.failures", "kind", "unavailable")).isEqualTo(MAX_ATTEMPTS);
        assertThat(registry.get("cce.edge.converter.exports.failed").counter().count()).isEqualTo(1);
        assertThat(count("cce.edge.converter.events.refused", "reason", "FAILED")).isZero();
    }

    @Test
    void skipsAnEventThatKeepsFailingWhileTheDatabaseIsAvailable() {
        CloudEventMessage failing = event("confirm/m-1/SENT/ACK");
        CloudEventMessage next = event("on_confirm/m-1/RECEIVED/ACK");
        doThrow(new IllegalStateException("cannot be processed")).when(matcher).processInboundEvent(failing);

        assertThat(delivery.deliver(List.of(failing, next))).isEqualTo(Outcome.ACCEPTED);

        verify(matcher, times(MAX_ATTEMPTS)).processInboundEvent(failing);
        verify(matcher).processInboundEvent(next);
        assertThat(count("cce.edge.converter.events.refused", "reason", "FAILED")).isEqualTo(1);
        assertThat(registry.get("cce.edge.converter.exports.failed").counter().count()).isZero();
    }

    @Test
    void goesOnWhenTheFacilityCannotBeRegistered() {
        CloudEventMessage event = event("confirm/m-1/SENT/ACK");
        doThrow(new IllegalStateException("facility")).when(facilities).upsertFacility(any());

        assertThat(delivery.deliver(List.of(event))).isEqualTo(Outcome.ACCEPTED);

        verify(matcher).processInboundEvent(event);
    }

    @Test
    void failsTheExportWhenInterruptedWhileWaitingToRetry() {
        CloudEventMessage event = event("confirm/m-1/SENT/ACK");
        doThrow(new IllegalStateException("cannot be processed")).when(matcher).processInboundEvent(event);
        MatcherDelivery slow = delivery(new CloudEventValidator(), facilities, matcher, new ConverterMetrics(registry),
                MAX_ATTEMPTS, Duration.ofSeconds(30));

        Thread.currentThread().interrupt();
        try {
            assertThat(slow.deliver(List.of(event))).isEqualTo(Outcome.RETRYABLE_FAILURE);
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }
        verify(matcher, times(1)).processInboundEvent(event);
    }

    @Test
    void doublesTheWaitAfterEachAttempt() {
        MatcherDelivery halfSecond = delivery(new CloudEventValidator(), facilities, matcher,
                new ConverterMetrics(registry), 5, Duration.ofMillis(500));

        assertThat(List.of(1, 2, 3, 4)).extracting(halfSecond::backoff).containsExactly(Duration.ofMillis(500),
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    @Test
    void tellsAnUnavailableDatabaseFromOtherFailures() {
        assertThat(MatcherDelivery.databaseUnavailable(new CannotCreateTransactionException("x"))).isTrue();
        assertThat(MatcherDelivery.databaseUnavailable(new CannotGetJdbcConnectionException("x"))).isTrue();
        assertThat(MatcherDelivery.databaseUnavailable(
                new JpaSystemException(new RuntimeException(new SQLTransientConnectionException("x"))))).isTrue();

        assertThat(MatcherDelivery.databaseUnavailable(new DataIntegrityViolationException("x"))).isFalse();
        assertThat(MatcherDelivery.databaseUnavailable(new IllegalStateException("x"))).isFalse();
    }

    private double count(String name, String tag, String value) {
        return registry.get(name).tag(tag, value).counter().count();
    }

    private static CloudEventMessage event(String id) {
        return CloudEventMessage.builder()
                .specversion("1.0")
                .id(id)
                .source("hmis-a.example.org")
                .type("network.sygnal.handoff." + id.substring(0, id.indexOf('/')))
                .subject("r-1")
                .time(OffsetDateTime.parse("2026-12-05T10:14:07.412Z"))
                .datacontenttype("application/json")
                .data(JsonMapper.builder().build().createObjectNode()
                        .put("schema", "cce-edge/handoff-event/1")
                        .put("action", id.substring(0, id.indexOf('/'))))
                .build();
    }
}
