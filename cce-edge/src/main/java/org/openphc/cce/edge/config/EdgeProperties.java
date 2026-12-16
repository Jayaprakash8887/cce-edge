package org.openphc.cce.edge.config;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * The edge's own keys, {@code cce.edge.*} (cce-edge-service.md section 4). Each key is added with the
 * code that reads it.
 */
@Component
@ConfigurationProperties(prefix = "cce.edge")
@Getter
@Setter
public class EdgeProperties {

    private Intake intake = new Intake();

    /**
     * The edge refuses to start without an intake key. When CCE_EDGE_INTAKE_API_KEY is unset, binding
     * leaves application.yml's placeholder as literal text, which would then be the key; that is
     * refused too.
     */
    @PostConstruct
    void check() {
        String apiKey = intake.getApiKey();
        if (apiKey == null || apiKey.isBlank() || apiKey.contains("${")) {
            throw new IllegalStateException("cce.edge.intake.apiKey is required: set CCE_EDGE_INTAKE_API_KEY");
        }
    }

    @Getter
    @Setter
    public static class Intake {

        /** The key the converter sends as {@code X-API-Key} on {@code POST /edge/v1/events}. */
        private String apiKey;
    }
}
