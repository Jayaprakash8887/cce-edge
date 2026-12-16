package org.openphc.cce.converter.otlp;

import io.grpc.BindableService;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.converter.config.ConverterProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * The OTLP gRPC listener, on {@code converter.otlp.grpcPort} (section 8). Started with the application
 * and stopped before it: a stop lets exports in progress finish, for as long as delivery can take
 * (CR-14), so ONIX gets its answer.
 *
 * <p>The port is reachable only inside the installation's network (CR-1); the listener itself has no
 * TLS and no authentication.
 */
@Slf4j
@Component
public class OtlpGrpcServer implements SmartLifecycle {

    /** About as long as one event can hold up an export, with the defaults of CR-14. */
    static final long STOP_GRACE_SECONDS = 35;

    private final int port;
    private final BindableService service;
    private volatile Server server;

    @Autowired
    public OtlpGrpcServer(ConverterProperties properties, OtlpGrpcLogsService service) {
        this(properties.converter().otlp().grpcPort(), service);
    }

    OtlpGrpcServer(int port, BindableService service) {
        this.port = port;
        this.service = service;
    }

    @Override
    public void start() {
        try {
            server = NettyServerBuilder.forPort(port).addService(service).build().start();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot listen for OTLP over gRPC on port " + port, e);
        }
        log.info("OTLP gRPC listener on port {}", server.getPort());
    }

    @Override
    public void stop() {
        Server running = server;
        if (running == null) {
            return;
        }
        running.shutdown();
        try {
            if (!running.awaitTermination(STOP_GRACE_SECONDS, TimeUnit.SECONDS)) {
                log.warn("Exports still in progress after {} s; stopping anyway", STOP_GRACE_SECONDS);
                running.shutdownNow();
            }
        } catch (InterruptedException e) {
            running.shutdownNow();
            Thread.currentThread().interrupt();
        }
        server = null;
    }

    @Override
    public boolean isRunning() {
        return server != null;
    }

    /** The port listened on: the configured one, or the one chosen for port 0 in tests. */
    int port() {
        return server != null ? server.getPort() : port;
    }
}
