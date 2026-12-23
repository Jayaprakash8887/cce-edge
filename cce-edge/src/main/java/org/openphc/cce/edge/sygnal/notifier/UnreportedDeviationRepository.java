package org.openphc.cce.edge.sygnal.notifier;

import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.common.entity.Deviation;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * The deviation notifier's claim on the {@code deviation} rows the SLA evaluator and the matcher write
 * (sygnal-exchange.md section 2.1). Native SQL: {@code reported_at} is the edge's own column (V9, C-14),
 * which cce-common-util's {@link Deviation} does not map, and JPQL has no {@code SKIP LOCKED}.
 */
@org.springframework.stereotype.Repository
public interface UnreportedDeviationRepository extends Repository<Deviation, UUID> {

    /**
     * The oldest row not yet reported, locked; rows another notifier holds are skipped (N-5). A
     * {@code MISSED} row waits until its step's {@code OVERDUE} row is reported, so that the deviation
     * it escalates exists.
     */
    @Query(nativeQuery = true, value = """
            SELECT d.* FROM deviation d
             WHERE d.reported_at IS NULL
               AND NOT (d.deviation_type = 'MISSED' AND EXISTS (
                     SELECT 1 FROM deviation o
                      WHERE o.step_instance_id = d.step_instance_id
                        AND o.deviation_type = 'OVERDUE' AND o.reported_at IS NULL))
             ORDER BY d.detected_at, d.id
             LIMIT 1
             FOR UPDATE SKIP LOCKED""")
    Optional<Deviation> claimNext();

    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE deviation SET reported_at = now() WHERE id = :id")
    int markReported(@Param("id") UUID deviationId);
}
