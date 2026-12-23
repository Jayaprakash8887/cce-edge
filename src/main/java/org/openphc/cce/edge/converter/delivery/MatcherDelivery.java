package org.openphc.cce.edge.converter.delivery;

import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.common.event.CloudEventMessage;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.converter.delivery.CloudEventValidator.InvalidEventException;
import org.openphc.cce.edge.converter.export.ExportHandler.Outcome;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.matcher.service.FacilityService;
import org.openphc.cce.matcher.service.MatcherEngine;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Hands the events of one export to the matcher, in this process, in the order they were built
 * (CR-13, CR-14). For each event it does what the matcher's Kafka consumer did with a record:
 * {@code facilityService.upsertFacility(event)}, whose failure is only logged, then
 * {@code matcherEngine.processInboundEvent(event)}, in the matcher's own transaction. The matcher
 * ignores an event it has already seen, so an export that ONIX sends again does no harm.
 *
 * <table>
 *   <caption>What follows each event</caption>
 *   <tr><th>When</th><th>Then</th></tr>
 *   <tr><td>processed, matched or not, or a repeat</td><td>the next event</td></tr>
 *   <tr><td>fails a check of {@link CloudEventValidator}</td><td>counted as refused, {@code INVALID}, and skipped</td></tr>
 *   <tr><td>processing throws</td><td>rolled back and tried again, up to {@code maxAttempts}, waiting
 *       {@code initialBackoff}, doubled after each attempt</td></tr>
 *   <tr><td>still throws, and the database is unavailable</td><td>the export fails, so that ONIX
 *       sends it again; the events after this one are not handed over</td></tr>
 *   <tr><td>still throws, for another reason</td><td>counted as refused, {@code FAILED}, and skipped</td></tr>
 * </table>
 *
 * <p>A retry also settles two events of a new referral processed at the same moment, by two exports
 * in progress at once: the second fails on the enrolment index (C-11), and its retry joins the
 * enrolment the first created.
 *
 * <p>Logs name an event by its id, never by its content.
 */
@Slf4j
@Component
public class MatcherDelivery {

    private final CloudEventValidator validator;
    private final FacilityService facilityService;
    private final MatcherEngine matcherEngine;
    private final ConverterMetrics metrics;
    private final int maxAttempts;
    private final Duration initialBackoff;

    @Autowired
    public MatcherDelivery(CloudEventValidator validator, FacilityService facilityService, MatcherEngine matcherEngine,
            ConverterMetrics metrics, EdgeProperties properties) {
        this(validator, facilityService, matcherEngine, metrics, properties.converter().maxAttempts(),
                properties.converter().initialBackoff());
    }

    MatcherDelivery(CloudEventValidator validator, FacilityService facilityService, MatcherEngine matcherEngine,
            ConverterMetrics metrics, int maxAttempts, Duration initialBackoff) {
        this.validator = validator;
        this.facilityService = facilityService;
        this.matcherEngine = matcherEngine;
        this.metrics = metrics;
        this.maxAttempts = maxAttempts;
        this.initialBackoff = initialBackoff;
    }

    /** @return {@code RETRYABLE_FAILURE} if ONIX must send the export again */
    public Outcome deliver(List<CloudEventMessage> events) {
        for (CloudEventMessage event : events) {
            if (!deliver(event)) {
                metrics.exportFailed();
                return Outcome.RETRYABLE_FAILURE;
            }
        }
        return Outcome.ACCEPTED;
    }

    /** @return {@code false} if the export must fail */
    private boolean deliver(CloudEventMessage event) {
        try {
            validator.validate(event);
        } catch (InvalidEventException e) {
            metrics.eventRefused(ConverterMetrics.Refusal.INVALID);
            log.warn("Event {} refused: {} is invalid", event.getId(), e.getField());
            return true;
        }
        for (int attempt = 1; ; attempt++) {
            try {
                process(event);
                metrics.eventProcessed(action(event));
                return true;
            } catch (RuntimeException e) {
                boolean unavailable = databaseUnavailable(e);
                metrics.processingFailure(unavailable);
                if (attempt < maxAttempts) {
                    Duration delay = backoff(attempt);
                    log.warn("Event {} not processed (attempt {}); retrying in {} ms", event.getId(), attempt,
                            delay.toMillis(), e);
                    if (!sleep(delay)) {
                        log.warn("Interrupted while retrying event {}; failing the export so that ONIX sends it "
                                + "again", event.getId());
                        return false;
                    }
                } else if (unavailable) {
                    log.error("Event {} not processed after {} attempts, the database unavailable; failing the "
                            + "export so that ONIX sends it again", event.getId(), attempt, e);
                    return false;
                } else {
                    metrics.eventRefused(ConverterMetrics.Refusal.FAILED);
                    log.error("Event {} not processed after {} attempts; skipped", event.getId(), attempt, e);
                    return true;
                }
            }
        }
    }

    /** As the matcher's Kafka consumer did, so that the matcher's log lines carry the event's ids. */
    private void process(CloudEventMessage event) {
        MDC.put("correlationId", event.getCorrelationid());
        MDC.put("source", event.getSource());
        MDC.put("eventType", event.getType());
        MDC.put("subject", event.getSubject());
        try {
            try {
                facilityService.upsertFacility(event);
            } catch (Exception e) {
                log.warn("Facility registration failed for facilityId={}; matcher processing will continue",
                        event.getFacilityid(), e);
            }
            matcherEngine.processInboundEvent(event);
        } finally {
            MDC.clear();
        }
    }

    /** The wait after attempt {@code n}: {@code initialBackoff}, doubled after each attempt. */
    Duration backoff(int attempt) {
        return initialBackoff.multipliedBy(1L << Math.min(attempt - 1, 20));
    }

    /**
     * Whether the failure is the database's: no connection, no transaction, or a transient error. ONIX
     * then sends the export again, by which time the database may be back. The pool's connection
     * timeout is short (3 s), so that each attempt fails fast while the database is down.
     */
    static boolean databaseUnavailable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof CannotCreateTransactionException
                    || cause instanceof DataAccessResourceFailureException
                    || cause instanceof TransientDataAccessException
                    || cause instanceof SQLTransientException
                    || cause instanceof SQLRecoverableException
                    || cause instanceof SQLNonTransientConnectionException) {
                return true;
            }
        }
        return false;
    }

    private static boolean sleep(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String action(CloudEventMessage event) {
        return event.getData() == null ? null : event.getData().path("action").asString(null);
    }
}
