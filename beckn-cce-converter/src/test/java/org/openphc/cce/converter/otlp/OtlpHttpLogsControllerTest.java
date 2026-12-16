package org.openphc.cce.converter.otlp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.rpc.Code;
import com.google.rpc.Status;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openphc.cce.converter.config.ConverterProperties;
import org.openphc.cce.converter.export.ExportHandler;
import org.openphc.cce.converter.export.ExportHandler.Outcome;
import org.openphc.cce.converter.record.AuditRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * {@code POST /v1/logs} over HTTP, on the OTLP port of a running converter, with the records ONIX
 * v1.9.4 sent (src/test/resources/otlp).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"converter.participantId=trial-a.example.org", "edge.apiKey=test-key"})
class OtlpHttpLogsControllerTest {

    private static final int OTLP_HTTP_PORT = freePort();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void ports(DynamicPropertyRegistry registry) {
        registry.add("converter.otlp.httpPort", () -> OTLP_HTTP_PORT);
        registry.add("converter.otlp.grpcPort", OtlpHttpLogsControllerTest::freePort);
    }

    @LocalServerPort
    int serverPort;

    @Autowired
    OtlpHttpListener listener;

    @Autowired
    ConverterProperties properties;

    @MockitoBean
    ExportHandler handler;

    @BeforeEach
    void accept() {
        when(handler.handle(any())).thenReturn(CompletableFuture.completedFuture(Outcome.ACCEPTED));
    }

    @Test
    void takesAProtobufExport() throws Exception {
        HttpResponse<byte[]> response = post(OTLP_HTTP_PORT, "application/x-protobuf", protobuf("export-mixed.json"), null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/x-protobuf");
        assertThat(response.body()).isEmpty();
        assertThat(handled()).extracting(AuditRecord::statusCode).containsExactly(200, 200, 401, 401, 401, 401);
    }

    @Test
    void takesAJsonExportWithItsIntegersAsText() throws Exception {
        // As the OTLP JSON encoding writes them, and as the fixture holds them (finding F-4).
        HttpResponse<byte[]> response = post(OTLP_HTTP_PORT, "application/json", json("export-confirm.json"), null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo("{}");
        List<AuditRecord> records = handled();
        assertThat(records).hasSize(2);
        assertThat(records.get(0).statusCode()).isEqualTo(200);
        assertThat(records.get(0).time()).isNotNull();
    }

    @Test
    void takesAJsonExportWithItsIntegersAsNumbers() throws Exception {
        String text = new String(json("export-confirm.json"), StandardCharsets.UTF_8)
                .replaceAll("\"(timeUnixNano|observedTimeUnixNano)\": \"(\\d+)\"", "\"$1\": $2")
                .replaceAll("\"intValue\": \"(\\d+)\"", "\"intValue\": $1");
        assertThat(text).doesNotContain("\"intValue\": \"");

        HttpResponse<byte[]> response =
                post(OTLP_HTTP_PORT, "application/json", text.getBytes(StandardCharsets.UTF_8), null);

        assertThat(response.statusCode()).isEqualTo(200);
        List<AuditRecord> records = handled();
        assertThat(records.get(0).statusCode()).isEqualTo(200);
        assertThat(records.get(0).time()).isNotNull();
    }

    @Test
    void takesAGzippedBody() throws Exception {
        HttpResponse<byte[]> response =
                post(OTLP_HTTP_PORT, "application/x-protobuf", gzip(protobuf("export-confirm.json")), "gzip");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(handled()).hasSize(2);
    }

    @Test
    void answers503WhenTheExportMustBeSentAgain() throws Exception {
        when(handler.handle(any())).thenReturn(CompletableFuture.completedFuture(Outcome.RETRYABLE_FAILURE));

        HttpResponse<byte[]> response = post(OTLP_HTTP_PORT, "application/x-protobuf", protobuf("export-confirm.json"), null);

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(Status.parseFrom(response.body()).getCode()).isEqualTo(Code.UNAVAILABLE_VALUE);
    }

    @Test
    void answers503WhenTheHandlerFails() throws Exception {
        when(handler.handle(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("boom")));

        HttpResponse<byte[]> response = post(OTLP_HTTP_PORT, "application/json", json("export-confirm.json"), null);

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).contains("\"code\": 14");
    }

    @Test
    void refusesABodyThatIsNotAnExport() throws Exception {
        HttpResponse<byte[]> protobuf = post(OTLP_HTTP_PORT, "application/x-protobuf", new byte[] {(byte) 0xff, 1, 2}, null);
        HttpResponse<byte[]> json = post(OTLP_HTTP_PORT, "application/json", "{\"resourceLogs\": 7".getBytes(), null);

        assertThat(protobuf.statusCode()).isEqualTo(400);
        assertThat(json.statusCode()).isEqualTo(400);
        verify(handler, never()).handle(any());
    }

    @Test
    void refusesAnotherContentTypeOrEncoding() throws Exception {
        HttpResponse<byte[]> text = post(OTLP_HTTP_PORT, "text/plain", "hello".getBytes(), null);
        HttpResponse<byte[]> brotli = post(OTLP_HTTP_PORT, "application/x-protobuf", protobuf("export-confirm.json"), "br");

        assertThat(text.statusCode()).isEqualTo(415);
        assertThat(brotli.statusCode()).isEqualTo(415);
        verify(handler, never()).handle(any());
    }

    @Test
    void servesEachPortOnlyItsOwnPaths() throws Exception {
        HttpResponse<byte[]> logsOnServerPort = post(serverPort, "application/x-protobuf", protobuf("export-confirm.json"), null);
        HttpResponse<byte[]> healthOnOtlpPort = get(OTLP_HTTP_PORT, "/actuator/health");
        HttpResponse<byte[]> healthOnServerPort = get(serverPort, "/actuator/health");

        assertThat(logsOnServerPort.statusCode()).isEqualTo(404);
        assertThat(healthOnOtlpPort.statusCode()).isEqualTo(404);
        assertThat(healthOnServerPort.statusCode()).isEqualTo(200);
        verify(handler, never()).handle(any());
    }

    @Test
    void portZeroTurnsTheListenerOff() throws Exception {
        TomcatServletWebServerFactory off = new TomcatServletWebServerFactory();
        listener.otlpHttpConnector(withHttpPort(0)).customize(off);
        TomcatServletWebServerFactory on = new TomcatServletWebServerFactory();
        listener.otlpHttpConnector(withHttpPort(4318)).customize(on);

        assertThat(off.getAdditionalConnectors()).isEmpty();
        assertThat(on.getAdditionalConnectors()).singleElement().satisfies(c -> assertThat(c.getPort()).isEqualTo(4318));

        MockHttpServletRequest request = new MockHttpServletRequest("POST", OtlpHttpLogsController.PATH);
        request.setLocalPort(serverPort);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new OtlpHttpListener.PortFilter(0).doFilter(request, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(404);
    }

    private List<AuditRecord> handled() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AuditRecord>> records = ArgumentCaptor.forClass(List.class);
        verify(handler).handle(records.capture());
        return records.getValue();
    }

    private ConverterProperties withHttpPort(int port) {
        ConverterProperties.Converter c = properties.converter();
        return new ConverterProperties(
                new ConverterProperties.Converter(new ConverterProperties.Otlp(c.otlp().grpcPort(), port),
                        c.handoffActions(), c.participantId()),
                properties.edge());
    }

    private static HttpResponse<byte[]> post(int port, String type, byte[] body, String encoding)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + OtlpHttpLogsController.PATH))
                .header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (encoding != null) {
            request.header("Content-Encoding", encoding);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> get(int port, String path) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static byte[] json(String name) throws IOException {
        try (InputStream in = OtlpHttpLogsControllerTest.class.getResourceAsStream("/otlp/" + name)) {
            return in.readAllBytes();
        }
    }

    private static byte[] protobuf(String name) throws IOException {
        return OtlpGrpcLogsServiceTest.fixture(name).toByteArray();
    }

    private static byte[] gzip(byte[] body) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(body);
        }
        return out.toByteArray();
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
