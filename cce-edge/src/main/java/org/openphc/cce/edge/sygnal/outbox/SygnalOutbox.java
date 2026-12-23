package org.openphc.cce.edge.sygnal.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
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
 * A row of {@code sygnal_outbox}: one flag to one receiver (sygnal-exchange.md section 4). Only the
 * columns that change are written on update, so the sender never writes back a value it did not set.
 */
@Entity
@Table(name = "sygnal_outbox")
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SygnalOutbox {

    public enum Status {
        PENDING, SENT, FAILED
    }

    /** Why a {@code FAILED} row failed. A {@code FAILED} row is final. */
    public enum FailureReason {
        /** The receiver has no live record in the network's registry. Nothing was sent. */
        NOT_REGISTERED,
        /** The receiver's side refused the flag: a 4xx other than 408 or 429, or a 2xx carrying a Nack. */
        REFUSED,
        /** No attempt succeeded within {@code cce.edge.outbox.maxAttempts}. */
        GAVE_UP
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** The deviation the flag belongs to. */
    @Column(name = "sygnal_deviation_id", nullable = false)
    private UUID deviationId;

    /** The served participant whose ONIX caller sends it. */
    @Column(name = "participant_id", nullable = false)
    private String participantId;

    /** The counter-party, or Case Management. */
    @Column(name = "receiver_id", nullable = false)
    private String receiverId;

    /**
     * The whole {@code sygnal/deviation/flag} message. The sender sets its {@code context.receiverUri};
     * its {@code messageId} never changes, retries included.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private JsonNode payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_reason")
    private FailureReason failureReason;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at", nullable = false)
    private OffsetDateTime nextAttemptAt;

    @Column(name = "last_status_code")
    private Integer lastStatusCode;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "sent_at")
    private OffsetDateTime sentAt;
}
