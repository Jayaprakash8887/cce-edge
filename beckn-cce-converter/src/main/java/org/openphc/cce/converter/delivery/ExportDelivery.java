package org.openphc.cce.converter.delivery;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.converter.deadletter.DeadLetterWriter;
import org.openphc.cce.converter.delivery.DeliveryPolicy.Accepted;
import org.openphc.cce.converter.delivery.DeliveryPolicy.DeadLetter;
import org.openphc.cce.converter.delivery.DeliveryPolicy.FailExport;
import org.openphc.cce.converter.delivery.DeliveryPolicy.Retry;
import org.openphc.cce.converter.delivery.DeliveryPolicy.Verdict;
import org.openphc.cce.converter.event.CloudEventMessage;
import org.openphc.cce.converter.export.ExportHandler.Outcome;
import org.openphc.cce.converter.metrics.ConverterMetrics;
import org.springframework.stereotype.Component;

/**
 * Delivers the events of one export (CR-13, CR-14). Every event is posted at once, without waiting for
 * another's answer, and each goes its own way: accepted, retried, or dead-lettered. There is no queue:
 * the export's own future holds everything in progress.
 *
 * <p>The export completes {@code ACCEPTED} when every event is accepted or on disk in the dead-letter
 * file. It completes {@code RETRYABLE_FAILURE} when the key is refused, when the edge stays unreachable,
 * or when a dead letter cannot be written. Then its events still waiting for a retry stop, and none is
 * dead-lettered after that, because ONIX sends the export again.
 *
 * <p>Logs name an event by its id, never by its content.
 */
@Slf4j
@Component
public class ExportDelivery {

    private final EdgeClient edge;
    private final DeliveryPolicy policy;
    private final DeadLetterWriter deadLetters;
    private final ConverterMetrics metrics;

    public ExportDelivery(EdgeClient edge, DeliveryPolicy policy, DeadLetterWriter deadLetters,
            ConverterMetrics metrics) {
        this.edge = edge;
        this.policy = policy;
        this.deadLetters = deadLetters;
        this.metrics = metrics;
    }

    public CompletableFuture<Outcome> deliver(List<CloudEventMessage> events) {
        AtomicBoolean failed = new AtomicBoolean();
        CompletableFuture<?>[] all = events.stream()
                .map(event -> deliver(event, 1, failed))
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(all)
                .thenApply(done -> failed.get() ? Outcome.RETRYABLE_FAILURE : Outcome.ACCEPTED);
    }

    private CompletableFuture<Void> deliver(CloudEventMessage event, int attempt, AtomicBoolean failed) {
        if (failed.get()) {
            return CompletableFuture.completedFuture(null);
        }
        return edge.post(event).thenCompose(answer -> {
            Verdict verdict = policy.decide(answer, attempt);
            switch (verdict) {
                case Accepted accepted -> {
                    metrics.eventDelivered(action(event));
                    return CompletableFuture.completedFuture(null);
                }
                case Retry retry -> {
                    metrics.deliveryFailure(retry.kind());
                    log.warn("Post of {} failed ({}, attempt {}); retrying in {} ms", event.id(),
                            describe(answer), attempt, retry.delay().toMillis());
                    return CompletableFuture
                            .runAsync(() -> { }, CompletableFuture.delayedExecutor(retry.delay().toMillis(),
                                    TimeUnit.MILLISECONDS))
                            .thenCompose(waited -> deliver(event, attempt + 1, failed));
                }
                case DeadLetter deadLetter -> {
                    metrics.deliveryFailure(deadLetter.kind());
                    deadLetter(event, deadLetter, answer, failed);
                    return CompletableFuture.completedFuture(null);
                }
                case FailExport fail -> {
                    metrics.deliveryFailure(fail.kind());
                    log.error("Post of {} failed ({}, attempt {}); failing the export so that ONIX sends it again",
                            event.id(), describe(answer), attempt);
                    failed.set(true);
                    return CompletableFuture.completedFuture(null);
                }
            }
        });
    }

    private void deadLetter(CloudEventMessage event, DeadLetter verdict, EdgeClient.Answer answer,
            AtomicBoolean failed) {
        if (failed.get()) {
            // ONIX sends the export again; the event will be posted again with it.
            return;
        }
        try {
            deadLetters.write(event, verdict.reason(), answer.status());
            metrics.deadLetter(verdict.reason());
            log.warn("Dead-lettered {} as {} ({})", event.id(), verdict.reason(), describe(answer));
        } catch (IOException e) {
            log.error("Cannot write the dead letter of {}; failing the export so that ONIX sends it again",
                    event.id(), e);
            failed.set(true);
        }
    }

    private static String action(CloudEventMessage event) {
        return event.data() == null ? null : event.data().path("action").asString(null);
    }

    private static String describe(EdgeClient.Answer answer) {
        return answer.failure() != null ? answer.failure().name() : "HTTP " + answer.status();
    }
}
