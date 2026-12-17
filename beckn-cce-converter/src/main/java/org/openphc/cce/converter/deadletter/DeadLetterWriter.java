package org.openphc.cce.converter.deadletter;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.openphc.cce.converter.config.ConverterProperties;
import org.openphc.cce.converter.event.CloudEventMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The dead-letter file of CR-15: {@code edge.deadLetterDir/events-<date>.jsonl}, the date in UTC, one
 * JSON line per event the edge could not take. A line holds the CloudEvent, never the record it was
 * built from, so it carries no more than the event does (CR-11).
 *
 * <p>A line is on disk ({@code fsync}) before {@link #write} returns, because the export is answered,
 * and ONIX drops the records, right after. Lines are written one at a time, so concurrent exports never
 * interleave them.
 */
@Component
public class DeadLetterWriter {

    /** Why an event was dead-lettered (CR-14). */
    public enum Reason {
        /** The edge answered {@code 400}: it cannot take the event. */
        REJECTED,
        /** The edge answered {@code 5xx} on every attempt. */
        FAILED,
        /** The edge did not answer within {@code edge.timeout} on the last attempt. */
        TIMEOUT
    }

    /**
     * One line of the file.
     *
     * @param status the edge's last HTTP status, absent after a timeout
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"time", "reason", "status", "event"})
    public record Line(String time, Reason reason, Integer status, CloudEventMessage event) {
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC);

    private final Path directory;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public DeadLetterWriter(ConverterProperties properties, JsonMapper json) {
        this(properties.edge().deadLetterDir(), json, Clock.systemUTC());
    }

    public DeadLetterWriter(Path directory, JsonMapper json, Clock clock) {
        this.directory = directory;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Appends the event's line to today's file, and returns when it is on disk.
     *
     * @throws IOException if the line could not be written: the event is not safe, and the export must
     *                     fail so that ONIX sends it again
     */
    public synchronized void write(CloudEventMessage event, Reason reason, Integer status) throws IOException {
        Instant now = clock.instant();
        byte[] line = json.writeValueAsBytes(new Line(now.toString(), reason, status, event));
        Files.createDirectories(directory);
        try (FileChannel file = FileChannel.open(fileFor(now),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer buffer = ByteBuffer.allocate(line.length + 1).put(line).put((byte) '\n').flip();
            while (buffer.hasRemaining()) {
                file.write(buffer);
            }
            file.force(true);
        }
    }

    /** {@code events-<date>.jsonl}, the date in UTC. */
    public Path fileFor(Instant time) {
        return directory.resolve("events-" + DATE.format(time) + ".jsonl");
    }
}
