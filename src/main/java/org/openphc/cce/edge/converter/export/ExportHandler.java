package org.openphc.cce.edge.converter.export;

import java.util.List;
import org.openphc.cce.edge.converter.record.AuditRecord;

/**
 * Handles the records of one OTLP export. The gRPC receiver answers ONIX only when this returns (CR-2),
 * so ONIX holds the records until then, and sends them again if the export fails.
 */
public interface ExportHandler {

    /**
     * @param records the export's records, in the order ONIX sent them
     * @return how to answer the export
     */
    Outcome handle(List<AuditRecord> records);

    enum Outcome {
        /** Every event built from the export was processed by the matcher, or refused and skipped. */
        ACCEPTED,
        /**
         * The export failed and ONIX should send it again: gRPC {@code UNAVAILABLE} (CR-14).
         */
        RETRYABLE_FAILURE
    }
}
