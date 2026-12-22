package org.openphc.cce.edge.converter.record;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.util.JsonFormat;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The items of section 2, read from exports that ONIX v1.9.4 sent (src/test/resources/otlp, captured
 * through the step 0 setup with facility A only).
 */
class AuditRecordReaderTest {

    private static final String A = "trial-a.example.org";
    private static final String B = "trial-b.example.org";
    private static final String PROCESS = "bap:trial-a.example.org:onix-a";

    private final AuditRecordReader reader = new AuditRecordReader();

    static ExportLogsServiceRequest fixture(String name) throws IOException {
        try (InputStream in = AuditRecordReaderTest.class.getResourceAsStream("/otlp/" + name)) {
            ExportLogsServiceRequest.Builder builder = ExportLogsServiceRequest.newBuilder();
            JsonFormat.parser().merge(new String(in.readAllBytes(), StandardCharsets.UTF_8), builder);
            return builder.build();
        }
    }

    @Test
    void readsEveryItemOfTheConfirmRequestRecord() throws IOException {
        List<AuditRecord> records = reader.read(fixture("export-confirm.json"));

        assertThat(records).hasSize(2);
        AuditRecord request = records.get(0);
        assertThat(request.isRequest()).isTrue();
        assertThat(request.body()).startsWith("{\"context\":{\"action\":\"confirm\"")
                .contains("\"coordinationId\":\"trial-referral-");
        assertThat(request.time()).isEqualTo(Instant.ofEpochSecond(1797414386L, 753717534L));
        assertThat(request.statusCode()).isEqualTo(200);
        assertThat(request.senderId()).isEqualTo(A);
        assertThat(request.receiverId()).isEqualTo(B);
        assertThat(request.parentId()).isEqualTo(PROCESS);
        assertThat(request.checkSum()).isEqualTo("0d2e200994c48a73666c7ca0f71898c278e8c5378bd9f17972652ff1b9e59a23");

        AuditRecord response = records.get(1);
        assertThat(response.direction()).isEqualTo("response");
        assertThat(response.isRequest()).isFalse();
        assertThat(response.body()).isEqualTo("{}");
    }

    @Test
    void keepsTheOrderOnixSentTheRecordsIn() throws IOException {
        List<AuditRecord> records = reader.read(fixture("export-mixed.json"));

        assertThat(records).extracting(AuditRecord::direction)
                .containsExactly("request", "response", "request", "response", "request", "response");
        assertThat(records).extracting(AuditRecord::statusCode).containsExactly(200, 200, 401, 401, 401, 401);
        assertThat(records).extracting(AuditRecordReaderTest::action)
                .containsExactly("on_status", null, "on_confirm", null, "sygnal/deviation/flag", null);
        assertThat(records).extracting(AuditRecord::time).isSorted();
    }

    @Test
    void readsTheSendersOfRefusedRequests() throws IOException {
        List<AuditRecord> records = reader.read(fixture("export-mixed.json"));

        // on_status sent by A as provider; on_confirm and the Sygnal flag refused at A, claimed from B.
        assertThat(records.get(0).senderId()).isEqualTo(A);
        assertThat(records.get(0).receiverId()).isEqualTo(B);
        assertThat(records.get(2).senderId()).isEqualTo(B);
        assertThat(records.get(2).receiverId()).isEqualTo(A);
        assertThat(records.get(4).senderId()).isEqualTo(B);
    }

    @Test
    void readsEveryResourceAndScopeInOrder() {
        ExportLogsServiceRequest export = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder()
                        .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(record("1")).addLogRecords(record("2")))
                        .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(record("3"))))
                .addResourceLogs(ResourceLogs.newBuilder()
                        .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(record("4"))))
                .build();

        assertThat(reader.read(export)).extracting(AuditRecord::checkSum).containsExactly("1", "2", "3", "4");
    }

    @Test
    void leavesAMissingItemNull() {
        AuditRecord record = reader.read(LogRecord.getDefaultInstance());

        assertThat(record).isEqualTo(new AuditRecord(null, null, null, null, null, null, null, null));
    }

    @Test
    void takesAStatusCodeWrittenAsText() {
        LogRecord record = LogRecord.newBuilder()
                .addAttributes(KeyValue.newBuilder().setKey("http.response.status_code")
                        .setValue(AnyValue.newBuilder().setStringValue("503")))
                .build();

        assertThat(reader.read(record).statusCode()).isEqualTo(503);
    }

    @Test
    void leavesABodyThatIsNotTextNull() {
        LogRecord record = LogRecord.newBuilder().setBody(AnyValue.newBuilder().setIntValue(7)).build();

        assertThat(reader.read(record).body()).isNull();
    }

    private static LogRecord record(String checkSum) {
        return LogRecord.newBuilder()
                .addAttributes(KeyValue.newBuilder().setKey("checkSum")
                        .setValue(AnyValue.newBuilder().setStringValue(checkSum)))
                .build();
    }

    private static String action(AuditRecord record) {
        int at = record.body().indexOf("\"action\":\"");
        return at < 0 ? null : record.body().substring(at + 10, record.body().indexOf('"', at + 10));
    }
}
