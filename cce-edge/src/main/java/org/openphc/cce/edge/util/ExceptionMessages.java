package org.openphc.cce.edge.util;

/**
 * Short texts for exceptions, for logs and results, wherever the edge calls another service. Copied
 * with the ONIX client from {@code cce-beckn-service}, where it is {@code Errors} (C-15).
 */
public final class ExceptionMessages {

    private ExceptionMessages() {
    }

    /** The innermost cause, as {@code ClassName: message}. */
    public static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
    }
}
