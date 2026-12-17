package org.openphc.cce.converter.deadletter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openphc.cce.converter.deadletter.DeadLetterWriter.Reason;
import org.openphc.cce.converter.event.CloudEventMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The dead-letter file of CR-15: one line per event, a file per UTC day. */
class DeadLetterWriterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path dir;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T10:15:30.123Z"));

    @Test
    void writesTheCloudEventTheReasonTheStatusAndTheTime() throws IOException {
        writer(dir).write(event("on_status/m-1/RECEIVED/ACK"), Reason.REJECTED, 400);

        List<String> lines = Files.readAllLines(dir.resolve("events-2026-12-17.jsonl"));
        assertThat(lines).hasSize(1);
        JsonNode line = JSON.readTree(lines.get(0));
        assertThat(line.propertyNames()).containsExactly("time", "reason", "status", "event");
        assertThat(line.path("time").asString()).isEqualTo("2026-12-17T10:15:30.123Z");
        assertThat(line.path("reason").asString()).isEqualTo("REJECTED");
        assertThat(line.path("status").asInt()).isEqualTo(400);
        assertThat(line.path("event")).isEqualTo(JSON.valueToTree(event("on_status/m-1/RECEIVED/ACK")));
    }

    @Test
    void leavesTheStatusOutAfterATimeout() throws IOException {
        writer(dir).write(event("e-1"), Reason.TIMEOUT, null);

        JsonNode line = JSON.readTree(Files.readAllLines(dir.resolve("events-2026-12-17.jsonl")).get(0));
        assertThat(line.has("status")).isFalse();
        assertThat(line.path("reason").asString()).isEqualTo("TIMEOUT");
    }

    @Test
    void appendsAndStartsANewFileEachUtcDay() throws IOException {
        DeadLetterWriter writer = writer(dir);
        writer.write(event("e-1"), Reason.FAILED, 503);
        clock.set(Instant.parse("2026-12-17T23:59:59.999Z"));
        writer.write(event("e-2"), Reason.FAILED, 503);
        clock.set(Instant.parse("2026-12-18T00:00:00Z"));
        writer.write(event("e-3"), Reason.FAILED, 503);

        assertThat(ids(dir.resolve("events-2026-12-17.jsonl"))).containsExactly("e-1", "e-2");
        assertThat(ids(dir.resolve("events-2026-12-18.jsonl"))).containsExactly("e-3");
    }

    @Test
    void createsTheDirectory() throws IOException {
        Path nested = dir.resolve("a/b");

        writer(nested).write(event("e-1"), Reason.REJECTED, 400);

        assertThat(nested.resolve("events-2026-12-17.jsonl")).exists();
    }

    @Test
    void neverInterleavesLinesWrittenAtOnce() throws Exception {
        DeadLetterWriter writer = writer(dir);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> writes = IntStream.range(0, 200)
                    .mapToObj(i -> pool.submit(() -> {
                        writer.write(event("e-" + i), Reason.FAILED, 503);
                        return null;
                    }))
                    .<Future<?>>map(f -> f)
                    .toList();
            for (Future<?> write : writes) {
                write.get();
            }
        } finally {
            pool.shutdown();
        }

        assertThat(ids(dir.resolve("events-2026-12-17.jsonl"))).hasSize(200).doesNotHaveDuplicates();
    }

    @Test
    void failsWhenTheLineCannotBeWritten() throws IOException {
        Path file = Files.writeString(dir.resolve("not-a-directory"), "x");

        assertThatThrownBy(() -> writer(file).write(event("e-1"), Reason.REJECTED, 400))
                .isInstanceOf(IOException.class);
    }

    private DeadLetterWriter writer(Path directory) {
        return new DeadLetterWriter(directory, JSON, clock);
    }

    private static List<String> ids(Path file) throws IOException {
        return Files.readAllLines(file).stream().map(l -> JSON.readTree(l).path("event").path("id").asString()).toList();
    }

    private static CloudEventMessage event(String id) {
        return new CloudEventMessage("1.0", id, "hmis-a.example.org", "network.sygnal.handoff.on_status", "r-1",
                "2026-12-05T10:14:07.412Z", "application/json", "t-1",
                JSON.readTree("{\"schema\":\"cce-edge/handoff-event/1\",\"action\":\"on_status\"}"));
    }

    /** A clock the test moves. */
    static final class MutableClock extends Clock {

        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
