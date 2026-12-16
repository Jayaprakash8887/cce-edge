package org.openphc.cce.edge.intake;

import java.util.List;
import org.openphc.cce.common.event.CloudEventMessage;
import org.openphc.cce.matcher.service.FacilityService;
import org.openphc.cce.matcher.service.MatcherEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /edge/v1/events}: the matcher's entry point without Kafka (C-13, R-6, D-5).
 *
 * <p>Does what the matcher's {@code InboundEventConsumer} did with a record from Kafka, in the calling
 * thread: {@code facilityService.upsertFacility(event)}, whose failure is only logged, then
 * {@code matcherEngine.processInboundEvent(event)}, in its own transaction. A repeated event is
 * recognised by the matcher, which keeps no second record of it, so it is answered {@code 202} as well.
 * What the consumer left to Kafka, retrying and dead-lettering, the converter does (CR-14).
 */
@RestController
public class EventIntakeController {

    static final String PATH = "/edge/v1/events";
    static final MediaType CLOUDEVENTS_JSON = MediaType.parseMediaType("application/cloudevents+json");
    private static final List<MediaType> ACCEPTED_TYPES = List.of(CLOUDEVENTS_JSON, MediaType.APPLICATION_JSON);

    private static final Logger log = LoggerFactory.getLogger(EventIntakeController.class);

    private final CloudEventValidator validator;
    private final FacilityService facilityService;
    private final MatcherEngine matcherEngine;

    public EventIntakeController(CloudEventValidator validator, FacilityService facilityService,
                                 MatcherEngine matcherEngine) {
        this.validator = validator;
        this.facilityService = facilityService;
        this.matcherEngine = matcherEngine;
    }

    /**
     * The {@code Content-Type} is checked here rather than with {@code consumes}: a request that matches
     * no handler would reach cce-common-util's {@code GlobalExceptionHandler} and be answered {@code 500},
     * which the converter would retry.
     */
    @PostMapping(PATH)
    public ResponseEntity<Void> receive(
            @RequestHeader(name = HttpHeaders.CONTENT_TYPE, required = false) MediaType contentType,
            @RequestBody CloudEventMessage event) throws HttpMediaTypeNotSupportedException {
        if (contentType == null || ACCEPTED_TYPES.stream().noneMatch(type -> type.equalsTypeAndSubtype(contentType))) {
            throw new HttpMediaTypeNotSupportedException(contentType, ACCEPTED_TYPES);
        }
        validator.validate(event);

        // As the consumer did, so that the matcher's log lines carry the event's ids.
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
            try {
                matcherEngine.processInboundEvent(event);
            } catch (RuntimeException e) {
                log.error("Event not processed, answered 503: cloudeventsId={}, source={}",
                        event.getId(), event.getSource(), e);
                throw e;
            }
        } finally {
            MDC.clear();
        }
        return ResponseEntity.accepted().build();
    }
}
