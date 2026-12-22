package org.openphc.cce.edge.onix;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link OnixClient} against a stand-in for ONIX's Sygnal caller module: how each answer, and each
 * missing answer, is classed (C-15, sygnal-exchange.md section 5). A success is sent; a permanent
 * refusal is a 4xx other than 408 or 429, or a 2xx carrying a Nack; everything else may be retried.
 */
class OnixClientTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ACK = "{\"message\":{\"status\":\"ACK\",\"messageId\":\"m-1\"}}";
    private static final String NACK = "{\"message\":{\"status\":\"NACK\",\"messageId\":\"m-1\","
            + "\"error\":{\"code\":\"30001\",\"message\":\"bad flag\"}}}";
    private static final JsonNode FLAG = JSON.readTree("{\"context\":{\"messageId\":\"m-1\"},\"message\":{}}");

    private HttpServer onix;
    private final AtomicReference<Answer> answer = new AtomicReference<>(new Answer(200, ACK, 0));
    private final AtomicReference<String> requested = new AtomicReference<>();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    /** What the stand-in answers: a status, a body, and how long it waits first. */
    private record Answer(int status, String body, long delayMillis) {
    }

    @BeforeEach
    void startOnix() throws IOException {
        onix = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        onix.createContext("/", exchange -> {
            requested.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath() + " "
                    + exchange.getRequestHeaders().getFirst("Content-Type") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Answer a = answer.get();
            sleep(a.delayMillis());
            byte[] body = a.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(a.status(), body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        onix.start();
    }

    @AfterEach
    void stopOnix() {
        onix.stop(0);
    }

    @Test
    void postsTheMessageToTheActionsPathUnencoded() {
        AdapterResult result = client(callerUrl() + "/", Duration.ofSeconds(5)).post("sygnal/deviation/flag", FLAG);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.isPermanentRefusal()).isFalse();
        assertThat(requested.get()).isEqualTo(
                "POST /sygnal/caller/sygnal/deviation/flag application/json " + FLAG.toString());
        assertThat(metrics.get("cce.edge.onix.call").tag("action", "sygnal/deviation/flag")
                .tag("outcome", "success").timer().count()).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0} {1}: success {2}, permanent refusal {3}")
    @CsvSource({
            "200, ACK,   true,  false",
            "202, '',    true,  false",
            "200, NACK,  false, true",
            "400, NACK,  false, true",
            "401, '',    false, true",
            "404, '',    false, true",
            "408, '',    false, false",
            "429, '',    false, false",
            "500, NACK,  false, false",
            "502, '',    false, false",
            "503, ACK,   false, false"})
    void classesEachAnswer(int status, String body, boolean success, boolean permanent) {
        answer.set(new Answer(status, switch (body) {
            case "ACK" -> ACK;
            case "NACK" -> NACK;
            default -> "";
        }, 0));

        AdapterResult result = client(callerUrl(), Duration.ofSeconds(5)).post("sygnal/deviation/flag", FLAG);

        assertThat(result.unreachable()).isFalse();
        assertThat(result.status()).isEqualTo(status);
        assertThat(result.isSuccess()).isEqualTo(success);
        assertThat(result.isPermanentRefusal()).isEqualTo(permanent);
        if ("NACK".equals(body)) {
            assertThat(result.reason()).isEqualTo("HTTP " + status + ": bad flag");
        }
    }

    /** No answer within the call timeout: retried, like an unreachable ONIX. */
    @Test
    void anAnswerTooLateIsUnreachable() {
        answer.set(new Answer(200, ACK, 2_000));

        AdapterResult result = client(callerUrl(), Duration.ofMillis(300)).post("sygnal/deviation/flag", FLAG);

        assertThat(result.unreachable()).isTrue();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isPermanentRefusal()).isFalse();
        assertThat(result.reason()).isNotBlank();
    }

    @Test
    void anOnixNotListeningIsUnreachable() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        AdapterResult result = client("http://127.0.0.1:" + closedPort, Duration.ofSeconds(2))
                .post("sygnal/deviation/flag", FLAG);

        assertThat(result.unreachable()).isTrue();
        assertThat(result.isPermanentRefusal()).isFalse();
        assertThat(metrics.get("cce.edge.onix.call").tag("outcome", "unreachable").timer().count()).isEqualTo(1);
    }

    @Test
    void dropsTrailingSlashesFromTheBaseAddress() {
        assertThat(OnixClientConfig.withoutTrailingSlash(" http://onix:8080/sygnal/caller// "))
                .isEqualTo("http://onix:8080/sygnal/caller");
        assertThat(OnixClientConfig.withoutTrailingSlash(null)).isEmpty();
    }

    private OnixClient client(String baseUrl, Duration timeout) {
        return new OnixClient(OnixClientConfig.build(baseUrl, timeout, JSON), JSON, metrics);
    }

    private String callerUrl() {
        return "http://127.0.0.1:" + onix.getAddress().getPort() + "/sygnal/caller";
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
