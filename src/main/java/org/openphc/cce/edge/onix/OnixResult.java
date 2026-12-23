package org.openphc.cce.edge.onix;

import tools.jackson.databind.JsonNode;

/**
 * What ONIX's Sygnal caller answered to a post of {@link OnixClient}. ONIX passes the receiver's answer
 * back, so this is the receiver's answer, or ONIX's own when it could not deliver the message.
 * {@code unreachable} is true when there was no answer at all. {@code AdapterResult} in
 * {@code cce-beckn-service} (C-15).
 */
public record OnixResult(int status, JsonNode body, boolean unreachable, String detail) {

    public static OnixResult unreachable(String detail) {
        return new OnixResult(0, null, true, detail);
    }

    public boolean isSuccess() {
        return !unreachable && status >= 200 && status < 300 && !bodySaysNack();
    }

    /** A 2xx answer whose body is a Nack counts as a refusal. */
    public boolean bodySaysNack() {
        return body != null && "NACK".equals(body.path("message").path("status").asString(""));
    }

    /**
     * True for an answer that the sender can fix only by changing the message: a 4xx (but not 408 or
     * 429), or a 2xx whose body is a Nack. A 5xx is temporary even when its body is a Nack: Sygnal
     * answers a receiver's own trouble with a 5xx Nack, and the message may be sent again.
     */
    public boolean isPermanentRefusal() {
        if (unreachable) {
            return false;
        }
        boolean clientError = status >= 400 && status < 500 && status != 408 && status != 429;
        return clientError || (status >= 200 && status < 300 && bodySaysNack());
    }

    /** A short reason, from the error in the body when there is one. */
    public String reason() {
        if (unreachable) {
            return detail;
        }
        String msg = body == null ? "" : body.path("message").path("error").path("message").asString("");
        return msg.isBlank() ? "HTTP " + status : "HTTP " + status + ": " + msg;
    }
}
