package org.openphc.cce.edge.onix;

/** Short texts for exceptions. */
public final class Errors {

    private Errors() {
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
