package org.openphc.cce.converter.otlp;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import com.google.rpc.Code;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPInputStream;
import lombok.extern.slf4j.Slf4j;
import org.openphc.cce.converter.export.ExportHandler;
import org.openphc.cce.converter.export.ExportHandler.Outcome;
import org.openphc.cce.converter.record.AuditRecord;
import org.openphc.cce.converter.record.AuditRecordReader;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /v1/logs}: OTLP over HTTP, as protobuf or JSON (section 2). It lets an OpenTelemetry
 * Collector sit in front of the converter later (L-1). Served only on {@code converter.otlp.httpPort}
 * ({@link OtlpHttpListener}).
 *
 * <p>The answers follow OTLP/HTTP: {@code 200} once the {@link ExportHandler} completes (CR-2);
 * {@code 503}, which exporters retry, when the export failed (CR-14); {@code 400} for a body that is
 * not an export, and {@code 415} for another content type or encoding, which exporters do not retry.
 * A failure carries a {@code google.rpc.Status} in the request's encoding.
 */
@Slf4j
@RestController
public class OtlpHttpLogsController {

    static final String PATH = "/v1/logs";
    static final MediaType PROTOBUF = MediaType.parseMediaType("application/x-protobuf");

    private static final JsonFormat.Parser JSON = JsonFormat.parser().ignoringUnknownFields();

    private final AuditRecordReader reader;
    private final ExportHandler handler;

    public OtlpHttpLogsController(AuditRecordReader reader, ExportHandler handler) {
        this.reader = reader;
        this.handler = handler;
    }

    @PostMapping(PATH)
    public CompletableFuture<ResponseEntity<byte[]>> export(HttpServletRequest request) throws IOException {
        MediaType type = contentType(request);
        if (type == null) {
            return done(failure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, Code.INVALID_ARGUMENT,
                    "Content-Type must be application/x-protobuf or application/json", false));
        }
        boolean json = MediaType.APPLICATION_JSON.equalsTypeAndSubtype(type);
        String encoding = request.getHeader(HttpHeaders.CONTENT_ENCODING);
        boolean gzip = "gzip".equalsIgnoreCase(encoding);
        if (encoding != null && !encoding.isBlank() && !gzip && !"identity".equalsIgnoreCase(encoding)) {
            return done(failure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, Code.INVALID_ARGUMENT,
                    "Content-Encoding must be gzip or none", json));
        }

        ExportLogsServiceRequest export;
        try (InputStream in = gzip ? new GZIPInputStream(request.getInputStream()) : request.getInputStream()) {
            export = json ? fromJson(in) : ExportLogsServiceRequest.parseFrom(in);
        } catch (IOException e) {
            // InvalidProtocolBufferException, or a broken gzip stream.
            log.warn("Refused an OTLP/HTTP body that is not a logs export: {}", e.getMessage());
            return done(failure(HttpStatus.BAD_REQUEST, Code.INVALID_ARGUMENT,
                    "the body is not an OTLP logs export", json));
        }

        CompletableFuture<ResponseEntity<byte[]>> answer = new CompletableFuture<>();
        try {
            List<AuditRecord> records = reader.read(export);
            handler.handle(records).whenComplete((outcome, error) -> {
                if (error != null) {
                    log.error("Export of {} records failed; answering 503", records.size(), error);
                }
                answer.complete(error == null && outcome == Outcome.ACCEPTED ? success(json) : unavailable(json));
            });
        } catch (RuntimeException e) {
            log.error("Export failed; answering 503", e);
            answer.complete(unavailable(json));
        }
        return answer;
    }

    private static MediaType contentType(HttpServletRequest request) {
        try {
            MediaType type = MediaType.parseMediaType(request.getContentType());
            return PROTOBUF.equalsTypeAndSubtype(type) || MediaType.APPLICATION_JSON.equalsTypeAndSubtype(type)
                    ? type
                    : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The OTLP JSON encoding: 64-bit integers as decimal strings or as numbers (finding F-4), enums as
     * numbers. Trace and span ids are hex there, where the protobuf JSON mapping expects base64; the
     * converter does not use them, and hex text decodes as base64 without error.
     */
    private static ExportLogsServiceRequest fromJson(InputStream in) throws IOException {
        ExportLogsServiceRequest.Builder builder = ExportLogsServiceRequest.newBuilder();
        try {
            JSON.merge(new String(in.readAllBytes(), StandardCharsets.UTF_8), builder);
        } catch (RuntimeException e) {
            // JSON that is not well formed.
            throw new InvalidProtocolBufferException(e.getMessage());
        }
        return builder.build();
    }

    private static ResponseEntity<byte[]> success(boolean json) {
        return ResponseEntity.ok()
                .contentType(json ? MediaType.APPLICATION_JSON : PROTOBUF)
                .body(json ? "{}".getBytes(StandardCharsets.UTF_8)
                        : ExportLogsServiceResponse.getDefaultInstance().toByteArray());
    }

    private static ResponseEntity<byte[]> unavailable(boolean json) {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, Code.UNAVAILABLE,
                "the edge could not take the export; send it again", json);
    }

    private static ResponseEntity<byte[]> failure(HttpStatus status, Code code, String message, boolean json) {
        com.google.rpc.Status body = com.google.rpc.Status.newBuilder()
                .setCode(code.getNumber())
                .setMessage(message)
                .build();
        byte[] bytes;
        try {
            bytes = json ? JsonFormat.printer().print(body).getBytes(StandardCharsets.UTF_8) : body.toByteArray();
        } catch (InvalidProtocolBufferException e) {
            bytes = new byte[0];
        }
        return ResponseEntity.status(status).contentType(json ? MediaType.APPLICATION_JSON : PROTOBUF).body(bytes);
    }

    private static CompletableFuture<ResponseEntity<byte[]>> done(ResponseEntity<byte[]> response) {
        return CompletableFuture.completedFuture(response);
    }
}
