package org.openphc.cce.converter.deadletter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openphc.cce.converter.deadletter.DeadLetterWriter.Reason;
import org.openphc.cce.converter.delivery.ExportDeliveryTest;
import org.openphc.cce.converter.delivery.ExportDeliveryTest.MockEdge;
import org.openphc.cce.converter.event.CloudEventMessage;
import tools.jackson.databind.json.JsonMapper;

/**
 * CR-15 and R-8: the replay posts each dead letter again, unchanged and in order, and says which were
 * accepted. Three attempts and 20 ms back-off keep the cases short.
 */
class ReplayDeadLettersCommandTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_ATTEMPTS = 3;
    private static final Instant DAY_1 = Instant.parse("2026-12-15T10:00:00Z");
    private static final Instant DAY_2 = Instant.parse("2026-12-16T10:00:00Z");

    @TempDir
    Path dir;

    private MockEdge edge;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);

    @BeforeEach
    void start() {
        edge = new MockEdge();
    }

    @AfterEach
    void stop() {
        edge.stop();
    }

    @Test
    void postsEachEventUnchangedAndInOrder() throws Exception {
        List<CloudEventMessage> events = List.of(event("e-0"), event("e-1"), event("e-2"));
        for (CloudEventMessage event : events) {
            writer(DAY_1).write(event, Reason.FAILED, 503);
        }
        byte[] before = Files.readAllBytes(file(DAY_1));

        int exit = command(edge.url()).replay(List.of(), out);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.OK);
        assertThat(edge.ids()).containsExactly("e-0", "e-1", "e-2");
        for (int i = 0; i < events.size(); i++) {
            assertThat(edge.requests().get(i).body()).isEqualTo(JSON.valueToTree(events.get(i)));
            assertThat(edge.requests().get(i).apiKey()).isEqualTo("test-key");
            assertThat(edge.requests().get(i).contentType()).isEqualTo("application/cloudevents+json");
        }
        assertThat(report()).contains("events-2026-12-15.jsonl:1 e-0 accepted (HTTP 202)",
                "events-2026-12-15.jsonl:3 e-2 accepted (HTTP 202)", "Done: 3 accepted, 0 not accepted, 0 not tried.");
        // The file is only read.
        assertThat(Files.readAllBytes(file(DAY_1))).isEqualTo(before);
    }

    @Test
    void replayingAgainIsHarmlessBecauseTheEdgeTakesARepeat() throws Exception {
        writer(DAY_1).write(event("e-0"), Reason.TIMEOUT, null);
        ReplayDeadLettersCommand command = command(edge.url());

        assertThat(command.replay(List.of(), out)).isEqualTo(ReplayDeadLettersCommand.OK);
        // The edge answers a repeat 2xx and ignores it (CR-14).
        edge.answer(id -> MockEdge.Reply.status(200));
        assertThat(command.replay(List.of(), out)).isEqualTo(ReplayDeadLettersCommand.OK);

        assertThat(edge.ids()).containsExactly("e-0", "e-0");
    }

    @Test
    void retriesAsDeliveryDoes() throws Exception {
        writer(DAY_1).write(event("e-0"), Reason.FAILED, 503);
        AtomicInteger posts = new AtomicInteger();
        edge.answer(id -> MockEdge.Reply.status(posts.incrementAndGet() == 1 ? 503 : 202));

        assertThat(command(edge.url()).replay(List.of(), out)).isEqualTo(ReplayDeadLettersCommand.OK);

        assertThat(edge.attempts("e-0")).isEqualTo(2);
        assertThat(report()).contains("e-0 HTTP 503 on attempt 1; retrying in 20 ms", "e-0 accepted (HTTP 202)");
    }

    @Test
    void reportsTheLinesStillNotAcceptedAndGoesOn() throws Exception {
        for (String id : List.of("e-0", "e-1", "e-2", "e-3")) {
            writer(DAY_1).write(event(id), Reason.FAILED, 503);
        }
        edge.answer(id -> switch (id) {
            case "e-1" -> MockEdge.Reply.status(400);
            case "e-2" -> MockEdge.Reply.status(503);
            default -> MockEdge.Reply.status(202);
        });

        int exit = command(edge.url()).replay(List.of(), out);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.NOT_ALL_ACCEPTED);
        assertThat(edge.attempts("e-1")).isEqualTo(1);
        assertThat(edge.attempts("e-2")).isEqualTo(MAX_ATTEMPTS);
        // e-3 still follows, after e-2's last attempt.
        assertThat(edge.ids()).containsExactly("e-0", "e-1", "e-2", "e-2", "e-2", "e-3");
        assertThat(report()).contains(
                "events-2026-12-15.jsonl:2 e-1 not accepted: HTTP 400, rejected",
                "events-2026-12-15.jsonl:3 e-2 not accepted: HTTP 503, failed",
                "events-2026-12-15.jsonl:4 e-3 accepted",
                "Done: 2 accepted, 2 not accepted, 0 not tried.");
    }

    @Test
    void stopsWhenTheKeyIsRefused() throws Exception {
        for (String id : List.of("e-0", "e-1", "e-2")) {
            writer(DAY_1).write(event(id), Reason.FAILED, 503);
        }
        edge.answer(id -> MockEdge.Reply.status(401));

        int exit = command(edge.url()).replay(List.of(), out);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.NOT_ALL_ACCEPTED);
        assertThat(edge.ids()).containsExactly("e-0");
        assertThat(report()).contains("Stopped: the edge refused the key (edge.apiKey). 2 line(s) after it were not tried.",
                "Done: 0 accepted, 1 not accepted, 2 not tried.");
    }

    @Test
    void stopsWhenTheEdgeCannotBeReached() throws Exception {
        writer(DAY_1).write(event("e-0"), Reason.FAILED, 503);
        writer(DAY_2).write(event("e-1"), Reason.FAILED, 503);
        URI closed = URI.create("http://127.0.0.1:" + ExportDeliveryTest.closedPort() + "/edge/v1/events");

        int exit = command(closed).replay(List.of(), out);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.NOT_ALL_ACCEPTED);
        assertThat(report()).contains("e-0 not accepted: UNREACHABLE, unavailable",
                "Stopped: the edge cannot be reached (edge.url). 1 line(s) after it were not tried.");
    }

    @Test
    void reportsAnUnreadableLineAndGoesOn() throws Exception {
        writer(DAY_1).write(event("e-0"), Reason.FAILED, 503);
        Files.writeString(file(DAY_1), "{\"time\":\"2026-12-15T10:00:00Z\",\"reason\":\"FAI\n\n",
                java.nio.file.StandardOpenOption.APPEND);
        writer(DAY_1).write(event("e-1"), Reason.FAILED, 503);

        int exit = command(edge.url()).replay(List.of(), out);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.NOT_ALL_ACCEPTED);
        assertThat(edge.ids()).containsExactly("e-0", "e-1");
        assertThat(report()).contains("events-2026-12-15.jsonl:2 unreadable: not a dead-letter line",
                "events-2026-12-15.jsonl:4 e-1 accepted", "Done: 2 accepted, 1 not accepted, 0 not tried.");
    }

    @Test
    void replaysEveryFileOldestFirstOrOnlyTheOneNamed() throws Exception {
        writer(DAY_2).write(event("e-2"), Reason.FAILED, 503);
        writer(DAY_1).write(event("e-1"), Reason.FAILED, 503);
        Files.writeString(dir.resolve("notes.txt"), "not a dead-letter file");
        ReplayDeadLettersCommand command = command(edge.url());

        assertThat(command.replay(List.of(), out)).isEqualTo(ReplayDeadLettersCommand.OK);
        assertThat(edge.ids()).containsExactly("e-1", "e-2");

        // A bare name is looked up in the dead-letter directory; a path is taken as it is.
        assertThat(command.replay(List.of("events-2026-12-16.jsonl"), out)).isEqualTo(ReplayDeadLettersCommand.OK);
        assertThat(command.replay(List.of(file(DAY_1).toString()), out)).isEqualTo(ReplayDeadLettersCommand.OK);
        assertThat(edge.ids()).containsExactly("e-1", "e-2", "e-2", "e-1");
    }

    @Test
    void refusesAFileThatIsNotThere() {
        int exit = command(edge.url()).replay(List.of("events-2026-01-01.jsonl"), out);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.UNUSABLE);
        assertThat(report()).contains("no such file: events-2026-01-01.jsonl");
        assertThat(edge.requests()).isEmpty();
    }

    @Test
    void hasNothingToDoWithoutDeadLetters() {
        int exit = command(edge.url()).replay(List.of(), out);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.OK);
        assertThat(report()).contains("No dead letters in " + dir);
    }

    @Test
    void runsFromTheConverterConfigurationWithoutItsListeners() throws Exception {
        writer(DAY_1).write(event("e-0"), Reason.FAILED, 503);
        // The converter's ports are taken, as they are beside a live converter: the command must not
        // need them.
        try (ServerSocket taken = new ServerSocket(0)) {
            int port = taken.getLocalPort();

            int exit = ReplayDeadLettersCommand.run(out,
                    "--edge.url=" + edge.url(), "--edge.apiKey=replay-key", "--converter.participantId=hmis-a.example.org",
                    "--edge.deadLetterDir=" + dir, "--server.port=" + port, "--converter.otlp.grpcPort=" + port);

            assertThat(exit).isEqualTo(ReplayDeadLettersCommand.OK);
        }
        assertThat(edge.ids()).containsExactly("e-0");
        assertThat(edge.requests().getFirst().apiKey()).isEqualTo("replay-key");
    }

    @Test
    void doesNotRunWithAnInvalidConfiguration() {
        int exit = ReplayDeadLettersCommand.run(out,
                "--edge.url=" + edge.url(), "--edge.apiKey=", "--converter.participantId=hmis-a.example.org",
                "--edge.deadLetterDir=" + dir);

        assertThat(exit).isEqualTo(ReplayDeadLettersCommand.UNUSABLE);
        assertThat(edge.requests()).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private ReplayDeadLettersCommand command(URI url) {
        return new ReplayDeadLettersCommand(
                ExportDeliveryTest.edgeClient(url, "test-key", Duration.ofMillis(300), JSON),
                ExportDeliveryTest.policy(MAX_ATTEMPTS, Duration.ofMillis(20)), JSON, dir);
    }

    private DeadLetterWriter writer(Instant now) {
        return new DeadLetterWriter(dir, JSON, Clock.fixed(now, ZoneOffset.UTC));
    }

    private Path file(Instant day) {
        return writer(day).fileFor(day);
    }

    private String report() {
        return output.toString(StandardCharsets.UTF_8);
    }

    private static CloudEventMessage event(String id) {
        return new CloudEventMessage("1.0", id, "hmis-a.example.org", "network.sygnal.handoff.on_status", "r-1",
                "2026-12-05T10:14:07.412Z", "application/json", "t-1",
                JSON.readTree("{\"schema\":\"cce-edge/handoff-event/1\",\"action\":\"on_status\","
                        + "\"observedAt\":\"2026-12-05T10:14:07.412Z\"}"));
    }
}
