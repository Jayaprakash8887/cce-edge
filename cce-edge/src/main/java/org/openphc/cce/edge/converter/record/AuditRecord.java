package org.openphc.cce.edge.converter.record;

import java.time.Instant;

/**
 * One ONIX audit record, as the items of docs/beckn-cce-converter.md section 2. An item the record
 * does not carry is {@code null}; the rules of section 3 decide what that means.
 *
 * @param body       {@code body.stringValue}: the Beckn message as JSON, reduced to the paths of the
 *                   audit fields file
 * @param time       {@code timeUnixNano}: when ONIX handled the message
 * @param direction  {@code audit.direction}: {@code request} or {@code response}
 * @param statusCode {@code http.response.status_code}
 * @param senderId   {@code sender.id}
 * @param receiverId {@code receiver.id}
 * @param parentId   {@code parent_id}: the ONIX process, {@code <role>:<subscriberId>:<podName>}
 * @param checkSum   {@code checkSum}: SHA-256 of the request body, in hex
 */
public record AuditRecord(
        String body,
        Instant time,
        String direction,
        Integer statusCode,
        String senderId,
        String receiverId,
        String parentId,
        String checkSum) {

    /** The {@code audit.direction} of a request record, the only kind the converter uses. */
    public static final String REQUEST = "request";

    public boolean isRequest() {
        return REQUEST.equals(direction);
    }
}
