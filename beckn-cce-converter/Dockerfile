# ==============================================================================
# beckn-cce-converter
# ==============================================================================
# A runtime image around the boot jar, which the Gradle build makes first:
#
#     ./gradlew bootJar
#     docker build -t beckn-cce-converter .
#
# The image holds no configuration of its own. The converter needs at least
# CONVERTER_PARTICIPANTID and EDGE_API_KEY, and does not start without them (README.md).
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine

# wget: the health check below.
RUN apk add --no-cache wget

RUN addgroup -g 1001 cce && adduser -u 1001 -G cce -s /bin/sh -D cce \
    && mkdir -p /var/lib/beckn-cce-converter/dead-letter \
    && chown -R cce:cce /var/lib/beckn-cce-converter

WORKDIR /app

COPY --chown=cce:cce build/libs/beckn-cce-converter.jar app.jar

USER cce

# Dead letters (CR-15) outlive the container, for an operator to replay.
VOLUME /var/lib/beckn-cce-converter/dead-letter

# 4317: OTLP over gRPC. 8080: actuator, health and metrics.
EXPOSE 4317 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["/usr/bin/wget", "--no-verbose", "--tries=1", "--spider", "http://127.0.0.1:8080/actuator/health"]

# Arguments after the image name reach the jar, for the replay command: replay-dead-letters [file ...].
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar \"$@\"", "--"]
