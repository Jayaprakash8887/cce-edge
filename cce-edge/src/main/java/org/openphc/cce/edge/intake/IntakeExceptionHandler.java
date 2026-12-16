package org.openphc.cce.edge.intake;

import java.util.stream.Collectors;
import org.openphc.cce.edge.intake.CloudEventValidator.InvalidEventException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.DatabindException;

/**
 * The intake endpoint's answers to errors (cce-edge-service.md section 7). The converter acts on the
 * status (CR-14): {@code 400} dead-letters the event, {@code 503} retries it.
 *
 * <p>Ordered first and limited to {@link EventIntakeController}, so that cce-common-util's
 * {@code GlobalExceptionHandler}, which answers {@code 500}, never handles this endpoint. No answer
 * echoes the request body or an exception message, which could carry the body's content.
 */
@RestControllerAdvice(assignableTypes = EventIntakeController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class IntakeExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(IntakeExceptionHandler.class);

    /** The body of every error answer: {@code { "error": { "code": ..., "message": ... } }}. */
    public record ErrorBody(Error error) {
        public record Error(String code, String message) {}
    }

    /** The same body as text, for the API key filter, which answers before Spring MVC. */
    static String json(String code, String message) {
        // Both are this package's constants: a code and a field or header name, with no quotes to escape.
        return "{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}";
    }

    @ExceptionHandler(InvalidEventException.class)
    ResponseEntity<ErrorBody> invalidEvent(InvalidEventException e) {
        log.warn("Event refused: {} is invalid", e.getField());
        return answer(HttpStatus.BAD_REQUEST, "INVALID_EVENT", e.getField());
    }

    /**
     * A body that is not JSON, or a property of the wrong type, such as a {@code time} that is not a
     * date. Named by the property's path where Jackson knows it.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorBody> unreadable(HttpMessageNotReadableException e) {
        String field = e.getCause() instanceof DatabindException databind && !databind.getPath().isEmpty()
                ? databind.getPath().stream()
                        .map(reference -> reference.getPropertyName() != null
                                ? reference.getPropertyName() : String.valueOf(reference.getIndex()))
                        .collect(Collectors.joining("."))
                : "body";
        log.warn("Event refused: {} is unreadable", field);
        return answer(HttpStatus.BAD_REQUEST, "INVALID_EVENT", field);
    }

    /** Another Content-Type is one of the checks, answered 400 like the others, so the converter's rules cover it. */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorBody> unsupportedMediaType(HttpMediaTypeNotSupportedException e) {
        log.warn("Event refused: Content-Type {}", e.getContentType());
        return answer(HttpStatus.BAD_REQUEST, "INVALID_EVENT", "Content-Type");
    }

    /**
     * Processing threw. The matcher's transaction has been rolled back, so nothing of the event was
     * kept, and the converter posts it again. {@link EventIntakeController} has logged it with the
     * event's id.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> processingFailed(Exception e) {
        return answer(HttpStatus.SERVICE_UNAVAILABLE, "PROCESSING_FAILED", "the event was not processed; retry");
    }

    private static ResponseEntity<ErrorBody> answer(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new ErrorBody(new ErrorBody.Error(code, message)));
    }
}
