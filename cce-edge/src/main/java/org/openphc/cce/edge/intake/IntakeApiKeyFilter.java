package org.openphc.cce.edge.intake;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.openphc.cce.edge.config.EdgeProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * {@code POST /edge/v1/events} needs the header {@code X-API-Key} equal to {@code cce.edge.intake.apiKey},
 * or it is answered {@code 401} (cce-edge-service.md section 7). Other paths are not checked here.
 */
@Component
public class IntakeApiKeyFilter extends OncePerRequestFilter {

    static final String HEADER = "X-API-Key";

    private static final Logger log = LoggerFactory.getLogger(IntakeApiKeyFilter.class);

    private final byte[] apiKey;

    public IntakeApiKeyFilter(EdgeProperties properties) {
        this.apiKey = properties.getIntake().getApiKey().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().equals(request.getContextPath() + EventIntakeController.PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String given = request.getHeader(HEADER);
        // Compared in constant time, so the answer's timing says nothing about the key.
        if (given == null || !MessageDigest.isEqual(apiKey, given.getBytes(StandardCharsets.UTF_8))) {
            log.warn("Intake refused: {} {}", HEADER, given == null ? "missing" : "wrong");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(IntakeExceptionHandler.json("UNAUTHORIZED", HEADER));
            return;
        }
        chain.doFilter(request, response);
    }
}
