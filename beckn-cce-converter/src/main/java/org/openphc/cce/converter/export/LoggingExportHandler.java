package org.openphc.cce.converter.export;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.converter.record.AuditRecord;
import org.springframework.stereotype.Component;

/**
 * Logs each export and accepts it. A stand-in until delivery to the edge is built (implementation plan
 * PR-08), which replaces it: until then, records are not posted anywhere.
 */
@Slf4j
@Component
public class LoggingExportHandler implements ExportHandler {

    @Override
    public CompletionStage<Outcome> handle(List<AuditRecord> records) {
        long requests = records.stream().filter(AuditRecord::isRequest).count();
        log.info("Export of {} records, {} of them requests; not delivered: delivery is not built yet",
                records.size(), requests);
        return CompletableFuture.completedFuture(Outcome.ACCEPTED);
    }
}
