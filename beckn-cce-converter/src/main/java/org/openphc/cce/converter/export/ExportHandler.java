package org.openphc.cce.converter.export;

import java.util.List;
import java.util.concurrent.CompletionStage;
import org.openphc.cce.converter.record.AuditRecord;

/**
 * Handles the records of one OTLP export. The receivers answer ONIX only when the returned stage
 * completes (CR-2), so ONIX holds the records until then, and sends them again if the export fails.
 */
public interface ExportHandler {

    /**
     * @param records the export's records, in the order ONIX sent them
     * @return completes when the export can be answered
     */
    CompletionStage<Outcome> handle(List<AuditRecord> records);

    enum Outcome {
        /** Every event built from the export was accepted by the edge or dead-lettered. */
        ACCEPTED,
        /**
         * The export failed and ONIX should send it again: gRPC {@code UNAVAILABLE}, HTTP {@code 503}
         * (CR-14).
         */
        RETRYABLE_FAILURE
    }
}
