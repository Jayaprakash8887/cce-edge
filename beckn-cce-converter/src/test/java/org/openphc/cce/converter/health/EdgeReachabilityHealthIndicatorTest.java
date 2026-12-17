package org.openphc.cce.converter.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Section 9: {@code DOWN} once the edge has been unreachable for more than one minute. */
class EdgeReachabilityHealthIndicatorTest {

    private Instant now = Instant.parse("2026-12-17T10:00:00Z");
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };
    private final EdgeReachabilityHealthIndicator indicator = new EdgeReachabilityHealthIndicator(clock);

    @Test
    void isUpBeforeAnyPost() {
        assertThat(status()).isEqualTo("UP");
        assertThat(indicator.health().getDetails()).isEmpty();
    }

    @Test
    void staysUpForTheFirstMinuteUnreachable() {
        indicator.unreachable();
        now = now.plus(Duration.ofSeconds(60));

        assertThat(status()).isEqualTo("UP");
        assertThat(indicator.health().getDetails()).containsEntry("edgeUnreachableSince", "2026-12-17T10:00:00Z");
    }

    @Test
    void isDownAfterOneMinuteUnreachable() {
        indicator.unreachable();
        now = now.plus(Duration.ofSeconds(30));
        indicator.unreachable();
        now = now.plus(Duration.ofSeconds(31));

        // Counted from the first failure, not the latest.
        assertThat(status()).isEqualTo("DOWN");
    }

    @Test
    void isUpAgainOnceTheEdgeIsReached() {
        indicator.unreachable();
        now = now.plus(Duration.ofMinutes(5));
        indicator.reached();

        assertThat(status()).isEqualTo("UP");
        assertThat(indicator.health().getDetails()).isEmpty();
    }

    private String status() {
        return indicator.health().getStatus().getCode();
    }
}
