package org.openphc.cce.edge.sygnal.deviation;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.openphc.cce.edge.sygnal.deviation.SygnalDeviation.ReporterStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** {@code sygnal_deviation} (sygnal-exchange.md section 4). */
@Repository
public interface SygnalDeviationRepository extends JpaRepository<SygnalDeviation, UUID> {

    /** The step's deviation, locked until the transaction ends, waiting for another holder. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SygnalDeviation> findByStepInstanceId(UUID stepInstanceId);

    /** A deviation this participant raised, for an {@code on_flag} that names it (C-16). */
    Optional<SygnalDeviation> findByIdAndParticipantId(UUID id, String participantId);

    /** The ids of the deviations with this status, oldest first. */
    @Query("SELECT d.id FROM SygnalDeviation d WHERE d.reporterStatus = :status ORDER BY d.createdAt, d.id")
    List<UUID> findIdsByReporterStatus(@Param("status") ReporterStatus status);

    /**
     * The deviation if it is still open, locked until the transaction ends; empty if another
     * transaction holds it (N-5). Native SQL, for {@code SKIP LOCKED}.
     */
    @Query(nativeQuery = true, value = """
            SELECT * FROM sygnal_deviation
             WHERE id = :id AND reporter_status = 'OPEN'
             FOR UPDATE SKIP LOCKED""")
    Optional<SygnalDeviation> lockIfOpen(@Param("id") UUID id);
}
