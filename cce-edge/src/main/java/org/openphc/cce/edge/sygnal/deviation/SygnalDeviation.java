package org.openphc.cce.edge.sygnal.deviation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

/**
 * A row of {@code sygnal_deviation}: one Sygnal deviation the edge raised, for one breached step
 * (sygnal-exchange.md section 4, D-12). Only the columns that change are written on update.
 */
@Entity
@Table(name = "sygnal_deviation")
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SygnalDeviation {

    public enum ReporterStatus {
        OPEN, CLOSED
    }

    /** The report's {@code id}, repeated by every flag about this deviation. Chosen by the notifier. */
    @Id
    private UUID id;

    /** The served participant that raised it. */
    @Column(name = "participant_id", nullable = false)
    private String participantId;

    /** The counter-party it was raised against. */
    @Column(name = "counterparty_id", nullable = false)
    private String counterpartyId;

    /** The referral: the report's {@code transitionRef}. */
    @Column(name = "referral_id", nullable = false)
    private String referralId;

    /** The breached step. One Sygnal deviation per step. */
    @Column(name = "step_instance_id", nullable = false, unique = true)
    private UUID stepInstanceId;

    @Column(name = "deviation_type", nullable = false)
    private String deviationType;

    @Column(nullable = false)
    private String severity;

    /** The step's state; null for a step that reports none, such as {@code received}. */
    @Column(name = "expected_state")
    private String expectedState;

    @Column(name = "observed_state")
    private String observedState;

    @Enumerated(EnumType.STRING)
    @Column(name = "reporter_status", nullable = false)
    private ReporterStatus reporterStatus;

    /** From the counter-party's {@code on_flag}; null until one arrives. */
    @Column(name = "respondent_status")
    private String respondentStatus;

    @Column(name = "respondent_status_at")
    private OffsetDateTime respondentStatusAt;

    /** When the deviation was sent to Case Management; null if it was not. */
    @Column(name = "escalated_at")
    private OffsetDateTime escalatedAt;

    /** The last report sent, without the envelope. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private JsonNode report;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @PrePersist
    void onInsert() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }
}
