package org.openphc.cce.edge.sygnal.outbox;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.edge.sygnal.outbox.SygnalOutbox.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;

/** {@code sygnal_outbox} (sygnal-exchange.md sections 4 and 5). */
@Repository
public interface SygnalOutboxRepository extends JpaRepository<SygnalOutbox, UUID> {

    /**
     * Claims one due {@code PENDING} row and locks it until the transaction ends. Rows another
     * transaction holds are skipped (N-5). A row is claimed only if it is the oldest pending row of
     * its deviation and receiver, so that a closing flag never overtakes the flag it closes, even while
     * that flag waits for a retry. Native SQL: JPQL has no {@code SKIP LOCKED} and no row comparison.
     */
    @Query(nativeQuery = true, value = """
            SELECT o.*
              FROM sygnal_outbox o
             WHERE o.status = 'PENDING'
               AND o.next_attempt_at <= now()
               AND NOT EXISTS (
                     SELECT 1 FROM sygnal_outbox e
                      WHERE e.status = 'PENDING'
                        AND e.sygnal_deviation_id = o.sygnal_deviation_id
                        AND e.receiver_id = o.receiver_id
                        AND (e.created_at, e.id) < (o.created_at, o.id))
             ORDER BY o.next_attempt_at, o.created_at
             LIMIT 1
             FOR UPDATE SKIP LOCKED""")
    Optional<SygnalOutbox> claimNext();

    Optional<SygnalOutbox> findFirstByDeviationIdAndReceiverIdOrderByCreatedAtAscIdAsc(UUID deviationId,
                                                                                    String receiverId);

    long countByStatus(Status status);

    /**
     * Queues a flag, due now, in the caller's transaction. {@code created_at} is the JVM's clock, which
     * moves on between two flags queued in one transaction, so they keep their order.
     */
    default UUID queue(UUID deviationId, String participantId, String receiverId, JsonNode payload) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        return save(SygnalOutbox.builder()
                .deviationId(deviationId)
                .participantId(participantId)
                .receiverId(receiverId)
                .payload(payload)
                .status(Status.PENDING)
                .attempts(0)
                .nextAttemptAt(now)
                .createdAt(now)
                .build()).getId();
    }

    /**
     * Whether the first flag of the deviation to the receiver failed (sygnal-exchange.md section 2.2).
     * False when none was queued, or when it is still pending or was sent.
     */
    default boolean firstFlagFailed(UUID deviationId, String receiverId) {
        return findFirstByDeviationIdAndReceiverIdOrderByCreatedAtAscIdAsc(deviationId, receiverId)
                .map(row -> row.getStatus() == Status.FAILED)
                .orElse(false);
    }

    default long countPending() {
        return countByStatus(Status.PENDING);
    }
}
