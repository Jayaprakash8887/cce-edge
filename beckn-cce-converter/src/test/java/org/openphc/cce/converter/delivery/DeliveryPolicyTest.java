package org.openphc.cce.converter.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openphc.cce.converter.deadletter.DeadLetterWriter.Reason;
import org.openphc.cce.converter.delivery.DeliveryPolicy.Accepted;
import org.openphc.cce.converter.delivery.DeliveryPolicy.DeadLetter;
import org.openphc.cce.converter.delivery.DeliveryPolicy.FailExport;
import org.openphc.cce.converter.delivery.DeliveryPolicy.FailureKind;
import org.openphc.cce.converter.delivery.DeliveryPolicy.Retry;
import org.openphc.cce.converter.delivery.EdgeClient.Answer;
import org.openphc.cce.converter.delivery.EdgeClient.Failure;

/** Every case of CR-14, with the defaults of section 8: five attempts, 0.5 s back-off, 5 s timeout. */
class DeliveryPolicyTest {

    private static final int MAX = 5;
    private final DeliveryPolicy policy = new DeliveryPolicy(MAX, Duration.ofMillis(500));

    @ParameterizedTest
    @ValueSource(ints = {200, 201, 202, 204, 299})
    void accepts2xxIncludingARepeat(int status) {
        assertThat(policy.decide(Answer.of(status), 1)).isEqualTo(new Accepted());
        assertThat(policy.decide(Answer.of(status), MAX)).isEqualTo(new Accepted());
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 405, 409, 413, 415, 422, 499})
    void deadLetters4xxAsRejectedWithoutRetrying(int status) {
        assertThat(policy.decide(Answer.of(status), 1)).isEqualTo(new DeadLetter(Reason.REJECTED, FailureKind.REJECTED));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void failsTheExportWhenTheKeyIsRefused(int status) {
        assertThat(policy.decide(Answer.of(status), 1)).isEqualTo(new FailExport(FailureKind.UNAUTHORISED));
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 502, 503, 504, 599, 408, 429, 302, 101})
    void retries5xxAndTheRestThenDeadLettersAsFailed(int status) {
        assertThat(policy.decide(Answer.of(status), 1)).isInstanceOfSatisfying(Retry.class,
                r -> assertThat(r.kind()).isEqualTo(FailureKind.FAILED));
        assertThat(policy.decide(Answer.of(status), MAX - 1)).isInstanceOf(Retry.class);
        assertThat(policy.decide(Answer.of(status), MAX)).isEqualTo(new DeadLetter(Reason.FAILED, FailureKind.FAILED));
    }

    @Test
    void retriesATimeoutThenDeadLettersItAsTimeout() {
        assertThat(policy.decide(Answer.of(Failure.TIMEOUT), 1)).isInstanceOfSatisfying(Retry.class,
                r -> assertThat(r.kind()).isEqualTo(FailureKind.TIMEOUT));
        assertThat(policy.decide(Answer.of(Failure.TIMEOUT), MAX))
                .isEqualTo(new DeadLetter(Reason.TIMEOUT, FailureKind.TIMEOUT));
    }

    @Test
    void retriesAnUnreachableEdgeThenFailsTheExport() {
        assertThat(policy.decide(Answer.of(Failure.UNREACHABLE), 1)).isInstanceOfSatisfying(Retry.class,
                r -> assertThat(r.kind()).isEqualTo(FailureKind.UNAVAILABLE));
        assertThat(policy.decide(Answer.of(Failure.UNREACHABLE), MAX))
                .isEqualTo(new FailExport(FailureKind.UNAVAILABLE));
    }

    @Test
    void waitsLongerAfterEachAttempt() {
        assertThat(IntStream.rangeClosed(1, MAX - 1).mapToObj(policy::backoff).map(Duration::toMillis))
                .containsExactly(500L, 1000L, 2000L, 4000L);
        assertThat(((Retry) policy.decide(Answer.of(503), 2)).delay()).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void holdsUpAnExportForAbout30SecondsAtMostWithTheDefaults() {
        // Five attempts that each time out after 5 s, and the four waits between them.
        Duration timeout = Duration.ofSeconds(5);
        Duration worst = timeout.multipliedBy(MAX);
        for (int attempt = 1; attempt < MAX; attempt++) {
            worst = worst.plus(policy.backoff(attempt));
        }
        assertThat(worst).isEqualTo(Duration.ofMillis(32_500));
    }
}
