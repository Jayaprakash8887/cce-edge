package org.openphc.cce.edge.onix;

/** Short texts for exceptions, for logs and results. {@code Errors} in {@code cce-beckn-service} (C-15). */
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
