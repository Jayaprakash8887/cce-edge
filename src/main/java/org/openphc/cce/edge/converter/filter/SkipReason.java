package org.openphc.cce.edge.converter.filter;

/** Why a record was skipped: the reasons of section 3.2, counted under CR-12. */
public enum SkipReason {
    /** CR-3: {@code audit.direction} is not {@code request}. */
    NOT_A_REQUEST,
    /** CR-4: the body is not JSON with a {@code context.action}. */
    NOT_AN_AUDIT_RECORD,
    /** CR-6: the action is not in {@code cce.edge.converter.handoffActions}. */
    NOT_A_HANDOFF,
    /** CR-7: neither {@code sender.id} nor {@code receiver.id} is the served facility. */
    UNKNOWN_PARTICIPANT
}
