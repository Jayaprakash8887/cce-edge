package org.openphc.cce.edge.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;

import com.google.protobuf.util.JsonFormat;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceResponse;
import io.opentelemetry.proto.collector.logs.v1.LogsServiceGrpc;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.converter.otlp.OtlpGrpcServer;
import org.openphc.cce.edge.support.PostgresIT;
import org.openphc.cce.matcher.service.TriggerMatchingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * The audit route inside the edge (C-13): an OTLP export, as ONIX sends it over gRPC, reaches the
 * matcher in the same process. The export is B's {@code on_status} received by A, the record behind the
 * contract example, and the edge serves A ({@code application-test.yml}).
 */
class ConverterIT extends PostgresIT {

    /** The example's message id, replaced in each test, so that each test's event is new. */
    private static final String EXAMPLE_MESSAGE_ID = "7c1d2e3f-4a5b-4c6d-8e9f-0a1b2c3d4e5f";

    @Autowired
    private OtlpGrpcServer otlp;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoSpyBean
    private TriggerMatchingService triggerMatching;

    private ManagedChannel channel;
    private LogsServiceGrpc.LogsServiceBlockingStub onix;
    private String messageId;

    @BeforeEach
    void connect() {
        channel = NettyChannelBuilder.forAddress("localhost", otlp.port()).usePlaintext().build();
        onix = LogsServiceGrpc.newBlockingStub(channel).withDeadlineAfter(30, TimeUnit.SECONDS);
        messageId = UUID.randomUUID().toString();
    }

    @AfterEach
    void disconnect() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void anExportReachesTheMatcherAndASecondSendingIsIgnored() throws IOException {
        ExportLogsServiceRequest export = export();

        assertThat(onix.export(export)).isEqualTo(ExportLogsServiceResponse.getDefaultInstance());
        assertThat(eventLog()).hasSize(1);

        // ONIX sends an export again when it got no answer; the matcher ignores the repeat.
        assertThat(onix.export(export)).isEqualTo(ExportLogsServiceResponse.getDefaultInstance());
        assertThat(eventLog()).hasSize(1);
    }

    /**
     * With the database unavailable, every attempt fails and is rolled back, so the export is answered
     * {@code UNAVAILABLE}. ONIX sends it again, and once the database is back the event is processed.
     */
    @Test
    void failsTheExportWhileTheDatabaseIsUnavailableSoThatOnixSendsItAgain() throws IOException {
        ExportLogsServiceRequest export = export();
        // Matching runs after the event log row is written, so the rollback is seen too.
        doThrow(new CannotCreateTransactionException("the database is down in a test"))
                .when(triggerMatching).getConditionOnlyTriggers();

        assertThatThrownBy(() -> onix.export(export))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
        assertThat(eventLog()).isEmpty();

        org.mockito.Mockito.reset(triggerMatching);
        assertThat(onix.export(export)).isEqualTo(ExportLogsServiceResponse.getDefaultInstance());
        assertThat(eventLog()).hasSize(1);
    }

    private List<String> eventLog() {
        return jdbc.queryForList("SELECT processing_status FROM matcher_event_log WHERE cloudevents_id = ?",
                String.class, "on_status/" + messageId + "/RECEIVED/ACK");
    }

    /** src/test/resources/records/on_status-accepted.json, with this test's message id. */
    private ExportLogsServiceRequest export() throws IOException {
        try (InputStream in = ConverterIT.class.getResourceAsStream("/records/on_status-accepted.json")) {
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace(EXAMPLE_MESSAGE_ID, messageId);
            ExportLogsServiceRequest.Builder builder = ExportLogsServiceRequest.newBuilder();
            JsonFormat.parser().merge(json, builder);
            return builder.build();
        }
    }
}
