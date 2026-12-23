package org.openphc.cce.edge.converter.otlp;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceResponse;
import io.opentelemetry.proto.collector.logs.v1.LogsServiceGrpc;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.edge.converter.export.ExportHandler;
import org.openphc.cce.edge.converter.export.ExportHandler.Outcome;
import org.openphc.cce.edge.converter.record.AuditRecord;
import org.openphc.cce.edge.converter.record.AuditRecordReader;
import org.springframework.stereotype.Component;

/**
 * {@code opentelemetry.proto.collector.logs.v1.LogsService/Export}, what ONIX v1.9.4 sends its audit
 * records to (section 2). It reads the export's records, hands them to the {@link ExportHandler}, and
 * answers when the handler returns (CR-2). Each export is handled on a thread of gRPC's own executor,
 * so several exports can be in progress at once.
 *
 * <p>A failure is answered {@code UNAVAILABLE}, which OTLP exporters retry, so ONIX keeps the records
 * and sends them again (CR-14). That includes an unexpected error: losing the records would be worse
 * than ONIX sending them again.
 */
@Slf4j
@Component
public class OtlpGrpcLogsService extends LogsServiceGrpc.LogsServiceImplBase {

    private final AuditRecordReader reader;
    private final ExportHandler handler;

    public OtlpGrpcLogsService(AuditRecordReader reader, ExportHandler handler) {
        this.reader = reader;
        this.handler = handler;
    }

    @Override
    public void export(ExportLogsServiceRequest request, StreamObserver<ExportLogsServiceResponse> answer) {
        try {
            List<AuditRecord> records = reader.read(request);
            if (handler.handle(records) == Outcome.ACCEPTED) {
                answer.onNext(ExportLogsServiceResponse.getDefaultInstance());
                answer.onCompleted();
            } else {
                answer.onError(unavailable("the edge could not take the export; send it again"));
            }
        } catch (RuntimeException e) {
            log.error("Export failed; answering UNAVAILABLE", e);
            answer.onError(unavailable("the export could not be handled"));
        }
    }

    private static RuntimeException unavailable(String description) {
        return Status.UNAVAILABLE.withDescription(description).asRuntimeException();
    }
}
