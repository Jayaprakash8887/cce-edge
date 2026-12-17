package org.openphc.cce.converter.deadletter;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.openphc.cce.converter.config.ConverterProperties;
import org.openphc.cce.converter.deadletter.DeadLetterWriter.Line;
import org.openphc.cce.converter.delivery.DeliveryPolicy;
import org.openphc.cce.converter.delivery.DeliveryPolicy.Accepted;
import org.openphc.cce.converter.delivery.DeliveryPolicy.DeadLetter;
import org.openphc.cce.converter.delivery.DeliveryPolicy.FailExport;
import org.openphc.cce.converter.delivery.DeliveryPolicy.FailureKind;
import org.openphc.cce.converter.delivery.DeliveryPolicy.Retry;
import org.openphc.cce.converter.delivery.EdgeClient;
import org.openphc.cce.converter.delivery.EdgeClient.Answer;
import org.openphc.cce.converter.event.CloudEventMessage;
import org.openphc.cce.converter.health.EdgeReachabilityHealthIndicator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code replay-dead-letters [file ...]} (CR-15): posts each dead letter's CloudEvent to the edge
 * again, one line at a time and in order, after its cause is fixed.
 *
 * <p>Without a file it replays every {@code events-*.jsonl} in {@code edge.deadLetterDir}, oldest
 * first. A file named without a directory is looked up there too. The files are only read: a line the
 * edge already took is answered as a repeat ({@code 2xx}) and ignored, so replaying again is harmless.
 *
 * <p>Each answer is handled as CR-14 says, with the same retries. A line the edge still cannot take is
 * reported and the next one follows. A refused key, or an edge that stays unreachable, stops the
 * replay, because every line after it would fail the same way.
 *
 * <p>It runs as its own process, from the converter's jar and with the converter's configuration, but
 * with no web server and no OTLP listener, so it can run beside a live converter. It prints one line
 * per dead letter, naming the event by its id, never by its content (CR-11).
 *
 * <p>Exit codes: {@code 0} every line was accepted; {@code 1} a line was not; {@code 2} a file could
 * not be read, or the configuration is not valid.
 */
public class ReplayDeadLettersCommand {

    public static final String NAME = "replay-dead-letters";

    static final int OK = 0;
    static final int NOT_ALL_ACCEPTED = 1;
    static final int UNUSABLE = 2;

    private final EdgeClient edge;
    private final DeliveryPolicy policy;
    private final JsonMapper json;
    private final Path deadLetterDir;

    @Autowired
    public ReplayDeadLettersCommand(EdgeClient edge, DeliveryPolicy policy, JsonMapper json,
            ConverterProperties properties) {
        this(edge, policy, json, properties.edge().deadLetterDir());
    }

    public ReplayDeadLettersCommand(EdgeClient edge, DeliveryPolicy policy, JsonMapper json, Path deadLetterDir) {
        this.edge = edge;
        this.policy = policy;
        this.json = json;
        this.deadLetterDir = deadLetterDir;
    }

    /**
     * Starts the command's own context, from the converter's configuration and these arguments, and
     * replays. Arguments in the form {@code --key=value} set configuration keys, as for the converter.
     *
     * @return the exit code
     */
    public static int run(PrintStream out, String... args) {
        SpringApplication application = new SpringApplication(Context.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        // Only warnings and errors, so that the report stands out. LOGGING_LEVEL_ROOT sets another level.
        application.setDefaultProperties(Map.of("logging.level.root", "WARN"));
        ConfigurableApplicationContext context;
        try {
            context = application.run(args);
        } catch (RuntimeException e) {
            // Spring Boot has already reported why, a missing key for instance.
            out.println("Cannot start: the configuration is not valid; see the error above.");
            return UNUSABLE;
        }
        try (context) {
            List<String> files = context.getBean(ApplicationArguments.class).getNonOptionArgs();
            return context.getBean(ReplayDeadLettersCommand.class).replay(files, out);
        }
    }

    /**
     * Replays the files, or every dead-letter file if none is named.
     *
     * @return the exit code
     */
    public int replay(List<String> names, PrintStream out) {
        List<Path> files;
        try {
            files = names.isEmpty() ? allFiles() : resolve(names);
        } catch (IOException e) {
            out.println("Cannot read the dead letters: " + e.getMessage());
            return UNUSABLE;
        }
        if (files.isEmpty()) {
            out.println("No dead letters in " + deadLetterDir);
            return OK;
        }

        Tally tally = new Tally();
        for (Path file : files) {
            List<String> lines;
            try {
                lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                out.println("Cannot read " + file + ": " + e.getMessage());
                return UNUSABLE;
            }
            out.println("Replaying " + file + " (" + lines.size() + " lines)");
            for (int i = 0; i < lines.size(); i++) {
                String where = file.getFileName() + ":" + (i + 1);
                if (lines.get(i).isBlank()) {
                    continue;
                }
                if (tally.stoppedBy != null) {
                    tally.notTried++;
                    continue;
                }
                replayLine(where, lines.get(i), tally, out);
            }
        }

        if (tally.stoppedBy != null) {
            out.println("Stopped: " + tally.stoppedBy + ". " + tally.notTried
                    + " line(s) after it were not tried.");
        }
        out.printf("Done: %d accepted, %d not accepted, %d not tried.%n",
                tally.accepted, tally.notAccepted, tally.notTried);
        return tally.notAccepted == 0 && tally.notTried == 0 ? OK : NOT_ALL_ACCEPTED;
    }

    private void replayLine(String where, String text, Tally tally, PrintStream out) {
        CloudEventMessage event = read(text);
        if (event == null) {
            out.println(where + " unreadable: not a dead-letter line");
            tally.notAccepted++;
            return;
        }
        for (int attempt = 1; ; attempt++) {
            Answer answer = edge.post(event).join();
            switch (policy.decide(answer, attempt)) {
                case Accepted accepted -> {
                    out.println(where + " " + event.id() + " accepted (" + describe(answer) + ")");
                    tally.accepted++;
                    return;
                }
                case Retry retry -> {
                    out.println(where + " " + event.id() + " " + describe(answer) + " on attempt " + attempt
                            + "; retrying in " + retry.delay().toMillis() + " ms");
                    if (!sleep(retry.delay().toMillis())) {
                        tally.notAccepted++;
                        tally.stoppedBy = "interrupted";
                        return;
                    }
                }
                case DeadLetter deadLetter -> {
                    out.println(where + " " + event.id() + " not accepted: " + describe(answer) + ", "
                            + deadLetter.kind().tag());
                    tally.notAccepted++;
                    return;
                }
                case FailExport fail -> {
                    out.println(where + " " + event.id() + " not accepted: " + describe(answer) + ", "
                            + fail.kind().tag());
                    tally.notAccepted++;
                    tally.stoppedBy = describe(fail.kind());
                    return;
                }
            }
        }
    }

    /** The line's event, or {@code null} if the line is not a dead letter. */
    private CloudEventMessage read(String text) {
        try {
            Line line = json.readValue(text, Line.class);
            return line == null || line.event() == null || line.event().id() == null ? null : line.event();
        } catch (JacksonException e) {
            return null;
        }
    }

    /** Every dead-letter file in the directory, oldest first: the names sort by date. */
    private List<Path> allFiles() throws IOException {
        if (!Files.isDirectory(deadLetterDir)) {
            return List.of();
        }
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(deadLetterDir, "events-*.jsonl")) {
            stream.forEach(files::add);
        }
        files.sort(null);
        return files;
    }

    /** The named files; a bare name is looked up in the dead-letter directory. */
    private List<Path> resolve(List<String> names) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String name : names) {
            Path file = Path.of(name);
            if (!Files.isRegularFile(file) && file.getParent() == null) {
                file = deadLetterDir.resolve(file);
            }
            if (!Files.isRegularFile(file)) {
                throw new IOException("no such file: " + name);
            }
            files.add(file);
        }
        return files;
    }

    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String describe(Answer answer) {
        return answer.failure() != null ? answer.failure().name() : "HTTP " + answer.status();
    }

    private static String describe(FailureKind kind) {
        return kind == FailureKind.UNAUTHORISED
                ? "the edge refused the key (edge.apiKey)"
                : "the edge cannot be reached (edge.url)";
    }

    private static final class Tally {
        int accepted;
        int notAccepted;
        int notTried;
        /** Why the replay stopped early, or {@code null}. */
        String stoppedBy;
    }

    /**
     * The command's context: the converter's configuration, Spring Boot's auto-configuration for the
     * JSON mapper and validation, and only the beans the replay needs. Not a {@code @Configuration}, so
     * the converter's own component scan does not pick it up.
     */
    @EnableAutoConfiguration
    @EnableConfigurationProperties(ConverterProperties.class)
    @Import({ReplayDeadLettersCommand.class, EdgeClient.class, DeliveryPolicy.class,
            EdgeReachabilityHealthIndicator.class})
    static class Context {
    }
}
