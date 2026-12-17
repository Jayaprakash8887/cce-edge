package org.openphc.cce.converter.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openphc.cce.converter.deadletter.DeadLetterWriter;
import org.openphc.cce.converter.event.CloudEventMessage;
import org.openphc.cce.converter.export.ExportHandler.Outcome;
import org.openphc.cce.converter.health.EdgeReachabilityHealthIndicator;
import org.openphc.cce.converter.metrics.ConverterMetrics;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * CR-13 and CR-14 against a mock edge on a free port. Three attempts, 20 ms back-off and a 300 ms
 * timeout keep the cases short.
 */
public class ExportDeliveryTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final int MAX_ATTEMPTS = 3;
    static final Duration TIMEOUT = Duration.ofMillis(300);

    @TempDir
    Path deadLetterDir;

    private MockEdge edge;
    private SimpleMeterRegistry registry;
    private EdgeReachabilityHealthIndicator reachability;
    private ExportDelivery delivery;

    @BeforeEach
    void start() {
        edge = new MockEdge();
        build(deadLetterDir, edge.url());
    }

    @AfterEach
    void stop() {
        edge.stop();
    }

    // ---------------------------------------------------------------- CR-13

    @Test
    void postsEveryEventOfAnExportAtOnce() throws Exception {
        // The edge answers nobody until all five posts are in progress: one at a time would never finish.
        CountDownLatch allArrived = new CountDownLatch(5);
        edge.answer(id -> {
            allArrived.countDown();
            await(allArrived);
            return MockEdge.Reply.status(202);
        });

        Outcome outcome = delivery.deliver(events(5)).get(5, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.ACCEPTED);
        assertThat(edge.ids()).hasSize(5);
        assertThat(delivered("confirm")).isEqualTo(5);
    }

    @Test
    void postsWithTheContentTypeAndTheKey() throws Exception {
        delivery.deliver(List.of(event("e-1"))).get(5, TimeUnit.SECONDS);

        MockEdge.Request request = edge.requests().get(0);
        assertThat(request.path()).isEqualTo("/edge/v1/events");
        assertThat(request.contentType()).isEqualTo("application/cloudevents+json");
        assertThat(request.apiKey()).isEqualTo("test-key");
        assertThat(request.body().path("id").asString()).isEqualTo("e-1");
        assertThat(request.body().path("data").path("action").asString()).isEqualTo("confirm");
    }

    @Test
    void completesTheExportOnlyAfterTheLastAnswer() throws Exception {
        edge.answer(id -> id.equals("e-2") ? MockEdge.Reply.delayed(202, 250) : MockEdge.Reply.status(202));

        var outcome = delivery.deliver(events(3));

        Thread.sleep(100);
        assertThat(outcome).isNotDone();
        assertThat(outcome.get(5, TimeUnit.SECONDS)).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    void aSlowEventHoldsUpNoOther() throws Exception {
        CountDownLatch released = new CountDownLatch(1);
        edge.answer(id -> {
            if (id.equals("e-0")) {
                await(released);
            }
            return MockEdge.Reply.status(202);
        });

        var outcome = delivery.deliver(events(4));

        // The other three are accepted while e-0 is still waiting.
        waitFor(() -> delivered("confirm") == 3);
        assertThat(outcome).isNotDone();
        released.countDown();
        assertThat(outcome.get(5, TimeUnit.SECONDS)).isEqualTo(Outcome.ACCEPTED);
    }

    // ---------------------------------------------------------------- CR-14

    @Test
    void acceptsARepeatAnswered200() throws Exception {
        edge.answer(id -> MockEdge.Reply.status(200));

        assertThat(delivery.deliver(List.of(event("e-1"))).get(5, TimeUnit.SECONDS)).isEqualTo(Outcome.ACCEPTED);
        assertThat(Files.exists(deadLetterDir.resolve("events-" + today() + ".jsonl"))).isFalse();
    }

    @Test
    void deadLettersAnEventTheEdgeRefuses() throws Exception {
        edge.answer(id -> MockEdge.Reply.status(id.equals("e-1") ? 400 : 202));

        Outcome outcome = delivery.deliver(events(3)).get(5, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.ACCEPTED);
        assertThat(edge.attempts("e-1")).isEqualTo(1);
        assertThat(deadLetters()).singleElement().satisfies(line -> {
            assertThat(line.path("reason").asString()).isEqualTo("REJECTED");
            assertThat(line.path("status").asInt()).isEqualTo(400);
            assertThat(line.path("event").path("id").asString()).isEqualTo("e-1");
        });
        assertThat(counter("beckn.cce.converter.dead.letters", "reason", "REJECTED")).isEqualTo(1);
        assertThat(counter("beckn.cce.converter.delivery.failures", "kind", "rejected")).isEqualTo(1);
        assertThat(delivered("confirm")).isEqualTo(2);
    }

    @Test
    void treatsOther4xxAsRefusedBut408And429AsRetryable() throws Exception {
        edge.answer(id -> MockEdge.Reply.status(switch (id) {
            case "e-0" -> 404;
            case "e-1" -> 408;
            default -> 429;
        }));

        delivery.deliver(events(3)).get(5, TimeUnit.SECONDS);

        assertThat(edge.attempts("e-0")).isEqualTo(1);
        assertThat(edge.attempts("e-1")).isEqualTo(MAX_ATTEMPTS);
        assertThat(edge.attempts("e-2")).isEqualTo(MAX_ATTEMPTS);
        assertThat(deadLetters()).extracting(line -> line.path("reason").asString())
                .containsExactlyInAnyOrder("REJECTED", "FAILED", "FAILED");
    }

    @Test
    void retriesA5xxAndAcceptsWhenItSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        edge.answer(id -> MockEdge.Reply.status(calls.incrementAndGet() < MAX_ATTEMPTS ? 503 : 202));

        Outcome outcome = delivery.deliver(List.of(event("e-1"))).get(5, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.ACCEPTED);
        assertThat(edge.attempts("e-1")).isEqualTo(MAX_ATTEMPTS);
        assertThat(deadLetters()).isEmpty();
        assertThat(counter("beckn.cce.converter.delivery.failures", "kind", "failed")).isEqualTo(MAX_ATTEMPTS - 1);
    }

    @Test
    void deadLettersAnEventThatFailsEveryAttempt() throws Exception {
        edge.answer(id -> MockEdge.Reply.status(503));

        Outcome outcome = delivery.deliver(List.of(event("e-1"))).get(5, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.ACCEPTED);
        assertThat(edge.attempts("e-1")).isEqualTo(MAX_ATTEMPTS);
        assertThat(deadLetters()).singleElement().satisfies(line -> {
            assertThat(line.path("reason").asString()).isEqualTo("FAILED");
            assertThat(line.path("status").asInt()).isEqualTo(503);
        });
    }

    @Test
    void deadLettersAnEventTheEdgeIsTooSlowFor() throws Exception {
        edge.answer(id -> MockEdge.Reply.delayed(202, TIMEOUT.toMillis() + 200));

        Outcome outcome = delivery.deliver(List.of(event("e-1"))).get(10, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.ACCEPTED);
        assertThat(edge.attempts("e-1")).isEqualTo(MAX_ATTEMPTS);
        assertThat(deadLetters()).singleElement().satisfies(line -> {
            assertThat(line.path("reason").asString()).isEqualTo("TIMEOUT");
            assertThat(line.has("status")).isFalse();
        });
        assertThat(counter("beckn.cce.converter.delivery.failures", "kind", "timeout")).isEqualTo(MAX_ATTEMPTS);
        assertThat(reachability.health().getStatus().getCode()).isEqualTo("UP");
    }

    @Test
    void failsTheExportWhenTheKeyIsRefused() throws Exception {
        // e-0 is refused; e-1 keeps failing, and its retries stop once the export has failed.
        edge.answer(id -> id.equals("e-0") ? MockEdge.Reply.status(401) : MockEdge.Reply.status(503));

        Outcome outcome = delivery.deliver(events(2)).get(5, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.RETRYABLE_FAILURE);
        assertThat(edge.attempts("e-0")).isEqualTo(1);
        assertThat(edge.attempts("e-1")).isLessThan(MAX_ATTEMPTS);
        assertThat(deadLetters()).isEmpty();
        assertThat(counter("beckn.cce.converter.delivery.failures", "kind", "unauthorised")).isEqualTo(1);
    }

    @Test
    void failsTheExportWhenTheEdgeIsUnreachable() throws Exception {
        build(deadLetterDir, URI.create("http://127.0.0.1:" + closedPort() + "/edge/v1/events"));

        Outcome outcome = delivery.deliver(events(2)).get(10, TimeUnit.SECONDS);

        assertThat(outcome).isEqualTo(Outcome.RETRYABLE_FAILURE);
        assertThat(deadLetters()).isEmpty();
        assertThat(counter("beckn.cce.converter.delivery.failures", "kind", "unavailable")).isEqualTo(2 * MAX_ATTEMPTS);
        assertThat(reachability.health().getDetails()).containsKey("edgeUnreachableSince");
    }

    @Test
    void failsTheExportWhenADeadLetterCannotBeWritten() throws Exception {
        Path notADirectory = Files.writeString(deadLetterDir.resolve("file"), "x");
        build(notADirectory, edge.url());
        edge.answer(id -> MockEdge.Reply.status(400));

        assertThat(delivery.deliver(List.of(event("e-1"))).get(5, TimeUnit.SECONDS))
                .isEqualTo(Outcome.RETRYABLE_FAILURE);
        assertThat(counter("beckn.cce.converter.dead.letters", "reason", "REJECTED")).isZero();
    }

    // ---------------------------------------------------------------- helpers

    private void build(Path dir, URI url) {
        registry = new SimpleMeterRegistry();
        ConverterMetrics metrics = new ConverterMetrics(registry);
        reachability = new EdgeReachabilityHealthIndicator();
        delivery = new ExportDelivery(
                new EdgeClient(url, "test-key", TIMEOUT, JSON, reachability),
                new DeliveryPolicy(MAX_ATTEMPTS, Duration.ofMillis(20)),
                new DeadLetterWriter(dir, JSON, Clock.systemUTC()),
                metrics);
    }

    /** An export delivery with these settings, for tests outside this package. */
    public static ExportDelivery delivery(URI url, String apiKey, Duration timeout, int maxAttempts,
            Duration initialBackoff, DeadLetterWriter deadLetters, JsonMapper json, ConverterMetrics metrics,
            EdgeReachabilityHealthIndicator reachability) {
        return new ExportDelivery(new EdgeClient(url, apiKey, timeout, json, reachability),
                new DeliveryPolicy(maxAttempts, initialBackoff), deadLetters, metrics);
    }

    /** An edge client, for tests outside this package. */
    public static EdgeClient edgeClient(URI url, String apiKey, Duration timeout, JsonMapper json) {
        return new EdgeClient(url, apiKey, timeout, json, new EdgeReachabilityHealthIndicator());
    }

    /** A delivery policy, for tests outside this package. */
    public static DeliveryPolicy policy(int maxAttempts, Duration initialBackoff) {
        return new DeliveryPolicy(maxAttempts, initialBackoff);
    }

    /** A free port with nothing listening on it. */
    public static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<JsonNode> deadLetters() throws IOException {
        Path file = deadLetterDir.resolve("events-" + today() + ".jsonl");
        if (!Files.exists(file)) {
            return List.of();
        }
        return Files.readAllLines(file).stream().map(JSON::readTree).toList();
    }

    private double delivered(String action) {
        var counter = registry.find("beckn.cce.converter.events.delivered").tag("action", action).counter();
        return counter == null ? 0 : counter.count();
    }

    private double counter(String name, String tag, String value) {
        return registry.get(name).tag(tag, value).counter().count();
    }

    private static String today() {
        return java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
    }

    static List<CloudEventMessage> events(int n) {
        return IntStream.range(0, n).mapToObj(i -> event("e-" + i)).toList();
    }

    static CloudEventMessage event(String id) {
        return new CloudEventMessage("1.0", id, "hmis-a.example.org", "network.sygnal.handoff.confirm", "r-1",
                "2026-12-05T10:14:07.412Z", "application/json", "t-1",
                JSON.readTree("{\"schema\":\"cce-edge/handoff-event/1\",\"action\":\"confirm\"}"));
    }

    public static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > until) {
                throw new AssertionError("condition not met within 5 s");
            }
            Thread.sleep(10);
        }
    }

    /**
     * A stand-in for the edge's intake: answers each post as told, by the event's id, and keeps what
     * it received. Each request has its own thread, so posts are answered in parallel.
     */
    public static final class MockEdge {

        public record Reply(int status, long delayMillis) {
            public static Reply status(int status) {
                return new Reply(status, 0);
            }

            public static Reply delayed(int status, long delayMillis) {
                return new Reply(status, delayMillis);
            }
        }

        public record Request(String path, String contentType, String apiKey, JsonNode body) {
        }

        private final HttpServer server;
        private final List<Request> requests = new CopyOnWriteArrayList<>();
        private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
        private volatile Function<String, Reply> answer = id -> Reply.status(202);

        public MockEdge() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/edge/v1/events", this::handle);
            server.start();
        }

        public URI url() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/edge/v1/events");
        }

        public void answer(Function<String, Reply> answer) {
            this.answer = answer;
        }

        public List<Request> requests() {
            return requests;
        }

        public List<String> ids() {
            return requests.stream().map(r -> r.body().path("id").asString()).toList();
        }

        public int attempts(String id) {
            AtomicInteger n = attempts.get(id);
            return n == null ? 0 : n.get();
        }

        public void stop() {
            server.stop(0);
        }

        private void handle(HttpExchange exchange) throws IOException {
            JsonNode body = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String id = body.path("id").asString();
            requests.add(new Request(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("X-API-Key"), body));
            attempts.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
            Reply reply = answer.apply(id);
            if (reply.delayMillis() > 0) {
                try {
                    Thread.sleep(reply.delayMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            try {
                exchange.sendResponseHeaders(reply.status(), -1);
            } catch (IOException e) {
                // The client gave up (timeout) and closed the connection.
            }
            exchange.close();
        }
    }
}
