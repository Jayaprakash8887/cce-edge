package org.openphc.cce.edge.onix;

import java.util.UUID;
import java.util.regex.Pattern;

/** Checks and makes the ids of Beckn and Sygnal messages. {@code Ids} in {@code cce-beckn-service} (C-15). */
public final class MessageIds {

    // UUID.fromString() accepts short forms such as "1-1-1-1-1". The Beckn schema does not.
    private static final Pattern UUID_FORM =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private MessageIds() {
    }

    public static boolean isUuid(String value) {
        return value != null && UUID_FORM.matcher(value).matches();
    }

    /** The given id when it is a UUID, otherwise a new one. Used for the {@code messageId} of an Ack. */
    public static String uuidOrRandom(String value) {
        return isUuid(value) ? value : UUID.randomUUID().toString();
    }
}
