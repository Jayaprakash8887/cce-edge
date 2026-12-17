package org.openphc.cce.converter.health;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Section 9: {@code /actuator/health} reports {@code DOWN} when the edge has been unreachable for more
 * than one minute. The edge client reports each post: any HTTP answer, or a timeout, shows the edge is
 * there; a refused or failed connection shows it is not. With no posts, nothing changes.
 */
@Component("edgeReachability")
public class EdgeReachabilityHealthIndicator implements HealthIndicator {

    static final Duration DOWN_AFTER = Duration.ofMinutes(1);

    private final Clock clock;
    /** When the edge was first found unreachable since it was last reached; {@code null} if reached. */
    private final AtomicReference<Instant> unreachableSince = new AtomicReference<>();

    @Autowired
    public EdgeReachabilityHealthIndicator() {
        this(Clock.systemUTC());
    }

    EdgeReachabilityHealthIndicator(Clock clock) {
        this.clock = clock;
    }

    public void reached() {
        unreachableSince.set(null);
    }

    public void unreachable() {
        unreachableSince.compareAndSet(null, clock.instant());
    }

    @Override
    public Health health() {
        Instant since = unreachableSince.get();
        if (since == null) {
            return Health.up().build();
        }
        Health.Builder health = Duration.between(since, clock.instant()).compareTo(DOWN_AFTER) > 0
                ? Health.down()
                : Health.up();
        return health.withDetail("edgeUnreachableSince", since.toString()).build();
    }
}
