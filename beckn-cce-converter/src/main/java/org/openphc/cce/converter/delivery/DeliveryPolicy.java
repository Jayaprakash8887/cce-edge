package org.openphc.cce.converter.delivery;

import java.time.Duration;
import org.openphc.cce.converter.config.ConverterProperties;
import org.openphc.cce.converter.deadletter.DeadLetterWriter.Reason;
import org.openphc.cce.converter.delivery.EdgeClient.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * What to do after each post, as CR-14 says, and how long to wait before the next attempt.
 *
 * <table>
 *   <caption>The edge's answer and what follows</caption>
 *   <tr><th>Answer</th><th>Verdict</th><th>When attempts run out</th></tr>
 *   <tr><td>{@code 2xx}</td><td>accepted, a repeat included</td><td></td></tr>
 *   <tr><td>{@code 400}, and any other {@code 4xx} but those below</td><td>dead letter {@code REJECTED}</td><td></td></tr>
 *   <tr><td>{@code 401}, {@code 403}</td><td>fail the export: the key is wrong for every event</td><td></td></tr>
 *   <tr><td>{@code 5xx}, {@code 408}, {@code 429}, any other code</td><td>retry</td><td>dead letter {@code FAILED}</td></tr>
 *   <tr><td>no answer within {@code edge.timeout}</td><td>retry</td><td>dead letter {@code TIMEOUT}</td></tr>
 *   <tr><td>connection refused or failed</td><td>retry</td><td>fail the export</td></tr>
 * </table>
 */
@Component
public class DeliveryPolicy {

    /** The kind of a failed post, the {@code kind} tag of {@code delivery_failures_total} (section 9). */
    public enum FailureKind {
        UNAVAILABLE, TIMEOUT, REJECTED, FAILED, UNAUTHORISED;

        public String tag() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** What follows one post. */
    public sealed interface Verdict permits Accepted, DeadLetter, FailExport, Retry {
    }

    public record Accepted() implements Verdict {
    }

    public record DeadLetter(Reason reason, FailureKind kind) implements Verdict {
    }

    /** The export is failed as retryable, so that ONIX sends it again. */
    public record FailExport(FailureKind kind) implements Verdict {
    }

    public record Retry(Duration delay, FailureKind kind) implements Verdict {
    }

    private final int maxAttempts;
    private final Duration initialBackoff;

    @Autowired
    public DeliveryPolicy(ConverterProperties properties) {
        this(properties.edge().maxAttempts(), properties.edge().initialBackoff());
    }

    DeliveryPolicy(int maxAttempts, Duration initialBackoff) {
        this.maxAttempts = maxAttempts;
        this.initialBackoff = initialBackoff;
    }

    /**
     * @param attempt the attempt that gave this answer, the first being {@code 1}
     */
    public Verdict decide(Answer answer, int attempt) {
        boolean last = attempt >= maxAttempts;
        if (answer.failure() == EdgeClient.Failure.UNREACHABLE) {
            return last ? new FailExport(FailureKind.UNAVAILABLE) : retry(attempt, FailureKind.UNAVAILABLE);
        }
        if (answer.failure() == EdgeClient.Failure.TIMEOUT) {
            return last ? new DeadLetter(Reason.TIMEOUT, FailureKind.TIMEOUT) : retry(attempt, FailureKind.TIMEOUT);
        }
        int status = answer.status();
        if (status >= 200 && status <= 299) {
            return new Accepted();
        }
        if (status == 401 || status == 403) {
            return new FailExport(FailureKind.UNAUTHORISED);
        }
        if (status >= 400 && status <= 499 && status != 408 && status != 429) {
            return new DeadLetter(Reason.REJECTED, FailureKind.REJECTED);
        }
        return last ? new DeadLetter(Reason.FAILED, FailureKind.FAILED) : retry(attempt, FailureKind.FAILED);
    }

    /** The wait after attempt {@code n}: {@code edge.initialBackoff}, doubled after each attempt. */
    Duration backoff(int attempt) {
        return initialBackoff.multipliedBy(1L << Math.min(attempt - 1, 20));
    }

    private Retry retry(int attempt, FailureKind kind) {
        return new Retry(backoff(attempt), kind);
    }
}
