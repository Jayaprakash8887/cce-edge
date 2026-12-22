package org.openphc.cce.edge.onix;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.openphc.cce.edge.util.ExceptionMessages;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Posts a Sygnal request, such as {@code sygnal/deviation/flag}, to the Sygnal caller module of the
 * installation's ONIX ({@code cce.edge.onixCallerUrl}). ONIX signs it and sends it to
 * {@code context.receiverUri}. The action holds slashes, so it is added to the path as it is, not as a
 * URI template variable (which would encode them as {@code %2F}).
 *
 * <p>Copied from {@code cce-beckn-service} (C-15): only the package, the client's qualifier, the
 * metric's name and the names of its result and helpers differ.
 */
@Component
public class OnixClient {

    private final RestClient client;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;

    public OnixClient(@Qualifier(OnixClientConfig.ONIX_CLIENT) RestClient client, ObjectMapper mapper,
                      MeterRegistry metrics) {
        this.client = client;
        this.mapper = mapper;
        this.metrics = metrics;
    }

    /** Never throws for a bad answer or a missing one. The result says what happened. */
    public OnixResult post(String action, JsonNode message) {
        Timer.Sample sample = Timer.start(metrics);
        String outcome = "error";
        try {
            OnixResult result = client.post()
                    .uri("/" + action)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(message)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        byte[] bytes = response.getBody().readAllBytes();
                        return new OnixResult(status, OnixResponseBody.parseOrNull(mapper, bytes), false, null);
                    });
            outcome = result.isSuccess() ? "success" : "refused";
            return result;
        } catch (RestClientException e) {
            outcome = "unreachable";
            return OnixResult.unreachable(ExceptionMessages.rootMessage(e));
        } finally {
            sample.stop(Timer.builder("cce.edge.onix.call").tag("action", action).tag("outcome", outcome)
                    .register(metrics));
        }
    }
}
