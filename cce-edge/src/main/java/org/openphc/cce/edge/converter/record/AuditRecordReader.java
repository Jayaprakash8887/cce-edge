package org.openphc.cce.edge.converter.record;

import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Reads an OTLP logs export into {@link AuditRecord}s, in the order ONIX sent them (CR-2): resource
 * by resource, scope by scope, record by record. Every record is read; choosing the ones that concern
 * the edge is for the rules of section 3.
 */
@Component
public class AuditRecordReader {

    static final String DIRECTION = "audit.direction";
    static final String STATUS_CODE = "http.response.status_code";
    static final String SENDER_ID = "sender.id";
    static final String RECEIVER_ID = "receiver.id";
    static final String PARENT_ID = "parent_id";
    static final String CHECK_SUM = "checkSum";

    public List<AuditRecord> read(ExportLogsServiceRequest export) {
        List<AuditRecord> records = new ArrayList<>();
        for (ResourceLogs resource : export.getResourceLogsList()) {
            for (ScopeLogs scope : resource.getScopeLogsList()) {
                for (LogRecord record : scope.getLogRecordsList()) {
                    records.add(read(record));
                }
            }
        }
        return List.copyOf(records);
    }

    AuditRecord read(LogRecord record) {
        Map<String, AnyValue> attributes = new HashMap<>();
        for (KeyValue attribute : record.getAttributesList()) {
            attributes.putIfAbsent(attribute.getKey(), attribute.getValue());
        }
        return new AuditRecord(
                record.hasBody() && record.getBody().hasStringValue() ? record.getBody().getStringValue() : null,
                time(record.getTimeUnixNano()),
                string(attributes.get(DIRECTION)),
                integer(attributes.get(STATUS_CODE)),
                string(attributes.get(SENDER_ID)),
                string(attributes.get(RECEIVER_ID)),
                string(attributes.get(PARENT_ID)),
                string(attributes.get(CHECK_SUM)));
    }

    /** {@code timeUnixNano} is a fixed64; 0 means unset. */
    private static Instant time(long unixNano) {
        if (unixNano == 0) {
            return null;
        }
        return Instant.ofEpochSecond(Math.floorDiv(unixNano, 1_000_000_000L), Math.floorMod(unixNano, 1_000_000_000L));
    }

    private static String string(AnyValue value) {
        return value != null && value.hasStringValue() ? value.getStringValue() : null;
    }

    /**
     * ONIX writes the status code as an {@code intValue} (finding F-4). A decimal {@code stringValue}
     * is taken too, so that a sender writing it as text does not lose the outcome.
     */
    private static Integer integer(AnyValue value) {
        if (value == null) {
            return null;
        }
        if (value.hasIntValue()) {
            long n = value.getIntValue();
            return n >= Integer.MIN_VALUE && n <= Integer.MAX_VALUE ? (int) n : null;
        }
        if (value.hasStringValue()) {
            try {
                return Integer.valueOf(value.getStringValue().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
