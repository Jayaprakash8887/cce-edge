package org.openphc.cce.edge.sygnal.deviation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code sygnal_deviation} (sygnal-exchange.md section 4), in SQL, as the outbox: the closing pass
 * locks rows with {@code SKIP LOCKED}. It joins the caller's transaction.
 */
@Repository
public class SygnalDeviationRepository {

    private static final String COLUMNS = """
            id, participant_id, counterparty_id, referral_id, step_instance_id, deviation_type, severity,
            expected_state, observed_state, reporter_status, respondent_status, respondent_status_at,
            escalated_at, report::text AS report, created_at, updated_at""";

    private final JdbcClient jdbc;
    private final JsonMapper mapper;

    public SygnalDeviationRepository(JdbcClient jdbc, JsonMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void insert(SygnalDeviation d) {
        jdbc.sql("""
                        INSERT INTO sygnal_deviation (id, participant_id, counterparty_id, referral_id, step_instance_id,
                                                      deviation_type, severity, expected_state, observed_state,
                                                      reporter_status, report)
                        VALUES (:id, :participant, :counterparty, :referral, :step, :type, :severity,
                                :expected, :observed, :status, CAST(:report AS jsonb))""")
                .param("id", d.id())
                .param("participant", d.participantId())
                .param("counterparty", d.counterpartyId())
                .param("referral", d.referralId())
                .param("step", d.stepInstanceId())
                .param("type", d.deviationType())
                .param("severity", d.severity())
                .param("expected", d.expectedState())
                .param("observed", d.observedState())
                .param("status", d.reporterStatus())
                .param("report", mapper.writeValueAsString(d.report()))
                .update();
    }

    /** The step's deviation, locked until the transaction ends, waiting for another holder. */
    public Optional<SygnalDeviation> lockByStep(UUID stepInstanceId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sygnal_deviation WHERE step_instance_id = :step FOR UPDATE")
                .param("step", stepInstanceId).query(this::row).optional();
    }

    /** The ids of the open deviations, oldest first. */
    public List<UUID> openIds() {
        return jdbc.sql("SELECT id FROM sygnal_deviation WHERE reporter_status = 'OPEN' ORDER BY created_at, id")
                .query(UUID.class).list();
    }

    /** The deviation if it is still open, locked until the transaction ends; empty if another holds it. */
    public Optional<SygnalDeviation> lockIfOpen(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + """

                         FROM sygnal_deviation WHERE id = :id AND reporter_status = 'OPEN'
                        FOR UPDATE SKIP LOCKED""")
                .param("id", id).query(this::row).optional();
    }

    public void escalated(UUID id) {
        jdbc.sql("UPDATE sygnal_deviation SET escalated_at = now(), updated_at = now() WHERE id = :id")
                .param("id", id).update();
    }

    public void closed(UUID id, JsonNode report) {
        jdbc.sql("""
                        UPDATE sygnal_deviation
                           SET reporter_status = 'CLOSED', report = CAST(:report AS jsonb), updated_at = now()
                         WHERE id = :id""")
                .param("id", id).param("report", mapper.writeValueAsString(report)).update();
    }

    public Optional<SygnalDeviation> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sygnal_deviation WHERE id = :id")
                .param("id", id).query(this::row).optional();
    }

    private SygnalDeviation row(ResultSet rs, int rowNum) throws SQLException {
        return new SygnalDeviation(
                rs.getObject("id", UUID.class),
                rs.getString("participant_id"),
                rs.getString("counterparty_id"),
                rs.getString("referral_id"),
                rs.getObject("step_instance_id", UUID.class),
                rs.getString("deviation_type"),
                rs.getString("severity"),
                rs.getString("expected_state"),
                rs.getString("observed_state"),
                rs.getString("reporter_status"),
                rs.getString("respondent_status"),
                rs.getObject("respondent_status_at", OffsetDateTime.class),
                rs.getObject("escalated_at", OffsetDateTime.class),
                mapper.readTree(rs.getString("report")),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}
