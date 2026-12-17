package org.openphc.cce.converter.delivery;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.openphc.cce.converter.config.ConverterProperties;
import org.openphc.cce.converter.event.CloudEventMessage;
import org.openphc.cce.converter.health.EdgeReachabilityHealthIndicator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Posts one CloudEvent to the edge (CR-13): {@code POST edge.url}, {@code Content-Type:
 * application/cloudevents+json}, {@code X-API-Key: edge.apiKey}, waiting at most {@code edge.timeout}.
 * Posts are asynchronous, so an export's events are all in progress at once.
 *
 * <p>It never fails: the future completes with the edge's status, or with the kind of failure. It also
 * tells the health indicator whether the edge was reached.
 */
@Component
public class EdgeClient {

    static final String CONTENT_TYPE = "application/cloudevents+json";
    static final String API_KEY_HEADER = "X-API-Key";

    /** A post that got no HTTP answer. */
    public enum Failure {
        /** No answer within {@code edge.timeout}: the edge is there, but slow. */
        TIMEOUT,
        /** The connection was refused or failed: the edge is not there. */
        UNREACHABLE
    }

    /** The result of one post: an HTTP status, or a failure. */
    public record Answer(Integer status, Failure failure) {

        static Answer of(int status) {
            return new Answer(status, null);
        }

        static Answer of(Failure failure) {
            return new Answer(null, failure);
        }
    }

    private final URI url;
    private final String apiKey;
    private final Duration timeout;
    private final JsonMapper json;
    private final EdgeReachabilityHealthIndicator reachability;
    private final HttpClient http;

    @Autowired
    public EdgeClient(ConverterProperties properties, JsonMapper json, EdgeReachabilityHealthIndicator reachability) {
        this(URI.create(properties.edge().url()), properties.edge().apiKey(), properties.edge().timeout(), json,
                reachability);
    }

    EdgeClient(URI url, String apiKey, Duration timeout, JsonMapper json, EdgeReachabilityHealthIndicator reachability) {
        this.url = url;
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.json = json;
        this.reachability = reachability;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public CompletableFuture<Answer> post(CloudEventMessage event) {
        HttpRequest request = HttpRequest.newBuilder(url)
                .timeout(timeout)
                .header("Content-Type", CONTENT_TYPE)
                .header(API_KEY_HEADER, apiKey)
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(event)))
                .build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .handle((response, error) -> {
                    Answer answer = response != null ? Answer.of(response.statusCode()) : Answer.of(failure(error));
                    if (answer.failure() == Failure.UNREACHABLE) {
                        reachability.unreachable();
                    } else {
                        reachability.reached();
                    }
                    return answer;
                });
    }

    /** A connect timeout means the edge is not there; any other timeout, that it is slow. */
    private static Failure failure(Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof HttpConnectTimeoutException) {
            return Failure.UNREACHABLE;
        }
        return cause instanceof HttpTimeoutException ? Failure.TIMEOUT : Failure.UNREACHABLE;
    }
}
