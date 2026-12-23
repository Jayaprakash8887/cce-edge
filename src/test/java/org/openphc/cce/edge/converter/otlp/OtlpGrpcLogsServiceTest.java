package org.openphc.cce.edge.converter.otlp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.converter.export.ExportHandler;
import org.openphc.cce.edge.converter.export.ExportHandler.Outcome;
import org.openphc.cce.edge.converter.record.AuditRecord;
import org.openphc.cce.edge.converter.record.AuditRecordReader;

/**
 * {@code LogsService/Export} over a real gRPC connection, to the {@link OtlpGrpcServer} on a free port,
 * as ONIX sends it.
 */
class OtlpGrpcLogsServiceTest {

    private OtlpGrpcServer server;
    private ManagedChannel channel;

    @AfterEach
    void stop() throws InterruptedException {
        if (channel != null) {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void handsTheRecordsToTheHandlerInOrderAndAnswers() throws IOException {
        Capture capture = new Capture(records -> Outcome.ACCEPTED);
        LogsServiceGrpc.LogsServiceBlockingStub stub = start(capture);

        ExportLogsServiceResponse response = stub.export(fixture("export-mixed.json"));

        assertThat(response).isEqualTo(ExportLogsServiceResponse.getDefaultInstance());
        assertThat(capture.records).hasSize(6);
        assertThat(capture.records).extracting(AuditRecord::statusCode).containsExactly(200, 200, 401, 401, 401, 401);
        assertThat(capture.records.get(0).body()).contains("\"action\":\"on_status\"");
    }

    @Test
    void answersOnlyWhenTheHandlerReturns() throws Exception {
        CountDownLatch released = new CountDownLatch(1);
        start(new Capture(records -> {
            await(released);
            return Outcome.ACCEPTED;
        }));
        LogsServiceGrpc.LogsServiceFutureStub stub = LogsServiceGrpc.newFutureStub(channel());

        var answer = stub.export(fixture("export-confirm.json"));

        assertThatThrownBy(() -> answer.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
        released.countDown();
        assertThat(answer.get(5, TimeUnit.SECONDS)).isEqualTo(ExportLogsServiceResponse.getDefaultInstance());
    }

    /** One export waiting on the matcher does not hold up another: each has a thread of its own. */
    @Test
    void handlesExportsAtTheSameTime() throws Exception {
        CountDownLatch released = new CountDownLatch(1);
        start(new Capture(records -> {
            if (records.size() == 2) {
                // export-confirm.json: held until the other export is answered.
                await(released);
            }
            return Outcome.ACCEPTED;
        }));
        LogsServiceGrpc.LogsServiceFutureStub stub = LogsServiceGrpc.newFutureStub(channel());

        var held = stub.export(fixture("export-confirm.json"));
        var other = stub.export(fixture("export-mixed.json"));

        assertThat(other.get(5, TimeUnit.SECONDS)).isEqualTo(ExportLogsServiceResponse.getDefaultInstance());
        assertThat(held).isNotDone();
        released.countDown();
        assertThat(held.get(5, TimeUnit.SECONDS)).isEqualTo(ExportLogsServiceResponse.getDefaultInstance());
    }

    @Test
    void answersUnavailableWhenTheExportMustBeSentAgain() throws IOException {
        LogsServiceGrpc.LogsServiceBlockingStub stub = start(new Capture(records -> Outcome.RETRYABLE_FAILURE));

        assertUnavailable(stub, fixture("export-confirm.json"));
    }

    @Test
    void answersUnavailableWhenTheHandlerThrows() throws IOException {
        LogsServiceGrpc.LogsServiceBlockingStub stub = start(new Capture(records -> {
            throw new IllegalStateException("boom");
        }));

        assertUnavailable(stub, fixture("export-confirm.json"));
    }

    @Test
    void acceptsAnEmptyExport() {
        Capture capture = new Capture(records -> Outcome.ACCEPTED);

        start(capture).export(ExportLogsServiceRequest.getDefaultInstance());

        assertThat(capture.records).isEmpty();
    }

    private LogsServiceGrpc.LogsServiceBlockingStub start(ExportHandler handler) {
        server = new OtlpGrpcServer(0, new OtlpGrpcLogsService(new AuditRecordReader(), handler));
        server.start();
        return LogsServiceGrpc.newBlockingStub(channel()).withDeadlineAfter(10, TimeUnit.SECONDS);
    }

    private ManagedChannel channel() {
        if (channel == null) {
            channel = NettyChannelBuilder.forAddress("localhost", server.port()).usePlaintext().build();
        }
        return channel;
    }

    private static void assertUnavailable(LogsServiceGrpc.LogsServiceBlockingStub stub, ExportLogsServiceRequest export) {
        assertThatThrownBy(() -> stub.export(export))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public static ExportLogsServiceRequest fixture(String name) throws IOException {
        try (InputStream in = OtlpGrpcLogsServiceTest.class.getResourceAsStream("/otlp/" + name)) {
            ExportLogsServiceRequest.Builder builder = ExportLogsServiceRequest.newBuilder();
            JsonFormat.parser().merge(new String(in.readAllBytes(), StandardCharsets.UTF_8), builder);
            return builder.build();
        }
    }

    /** Keeps the records it is given and answers as told. */
    private static final class Capture implements ExportHandler {

        private final Function<List<AuditRecord>, Outcome> answer;
        private volatile List<AuditRecord> records;

        Capture(Function<List<AuditRecord>, Outcome> answer) {
            this.answer = answer;
        }

        @Override
        public Outcome handle(List<AuditRecord> records) {
            this.records = records;
            return answer.apply(records);
        }
    }
}
