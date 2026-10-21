package com.incidentradar.api.ingest.otlp;

import com.incidentradar.api.config.OpenApiConfig;
import com.incidentradar.api.ingest.IngestDtos.IngestEvent;
import com.incidentradar.api.ingest.IngestDtos.IngestResult;
import com.incidentradar.api.ingest.IngestService;
import com.incidentradar.api.ingest.IngestionPrincipal;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsPartialSuccess;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceResponse;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsPartialSuccess;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceResponse;
import io.opentelemetry.proto.collector.trace.v1.ExportTracePartialSuccess;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * OpenTelemetry ingestion (OTLP/HTTP, protobuf or JSON, optionally gzip): point any OpenTelemetry SDK or
 * Collector at {@code <api>/api/ingest/otlp} with the header {@code X-Ingestion-Key}. The key decides the
 * service, as for the native endpoint.
 *
 * <p>Traces and logs are stored (see {@link OtlpMapper}); each export also counts as a heartbeat, and a new
 * {@code service.version} is recorded as a deployment. Metrics are acknowledged but not stored: request metrics
 * come from server spans. Answers follow the specification: 200 with the number of rejected records in a
 * partial success.
 */
@RestController
@RequestMapping("/api/ingest/otlp/v1")
public class OtlpController {

    static final MediaType PROTOBUF = MediaType.parseMediaType("application/x-protobuf");
    static final int MAX_RECORDS = 10_000;
    /** Decompressed body: guards against a small gzip expanding to gigabytes. */
    static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    private final IngestService ingest;
    private final JsonMapper json;
    private final MeterRegistry meters;
    private final String minLogLevel;

    public OtlpController(
            IngestService ingest,
            JsonMapper json,
            MeterRegistry meters,
            @Value("${incidentradar.ingest.otlp-min-log-level:INFO}") String minLogLevel) {
        this.ingest = ingest;
        this.json = json;
        this.meters = meters;
        this.minLogLevel = minLogLevel;
    }

    private record Outcome(int rejected, String error) {}

    @Operation(
            summary = "OTLP/HTTP traces (server spans become requests)",
            security = @SecurityRequirement(name = OpenApiConfig.INGESTION_KEY))
    @PostMapping("/traces")
    public ResponseEntity<byte[]> traces(
            @AuthenticationPrincipal IngestionPrincipal principal, HttpServletRequest request) throws IOException {
        boolean protobuf = protobuf(request);
        byte[] body = body(request);
        var spans = protobuf ? OtlpDecoder.spans(body) : OtlpDecoder.spans(json.readTree(body));
        var outcome = store(principal, OtlpMapper.requests(spans), versions(spans, OtlpRecords.Span::resource));
        count(principal, "traces", spans.size());
        if (protobuf) {
            var response = ExportTraceServiceResponse.newBuilder();
            if (outcome.rejected() > 0) {
                response.setPartialSuccess(ExportTracePartialSuccess.newBuilder()
                        .setRejectedSpans(outcome.rejected())
                        .setErrorMessage(outcome.error()));
            }
            return protobuf(response.build().toByteArray());
        }
        return json(partialSuccess("rejectedSpans", outcome));
    }

    @Operation(summary = "OTLP/HTTP logs", security = @SecurityRequirement(name = OpenApiConfig.INGESTION_KEY))
    @PostMapping("/logs")
    public ResponseEntity<byte[]> logs(
            @AuthenticationPrincipal IngestionPrincipal principal, HttpServletRequest request) throws IOException {
        boolean protobuf = protobuf(request);
        byte[] body = body(request);
        var logs = protobuf ? OtlpDecoder.logs(body) : OtlpDecoder.logs(json.readTree(body));
        var outcome = store(
                principal,
                OtlpMapper.logs(logs, minLogLevel, Instant.now()),
                versions(logs, OtlpRecords.Log::resource));
        count(principal, "logs", logs.size());
        if (protobuf) {
            var response = ExportLogsServiceResponse.newBuilder();
            if (outcome.rejected() > 0) {
                response.setPartialSuccess(ExportLogsPartialSuccess.newBuilder()
                        .setRejectedLogRecords(outcome.rejected())
                        .setErrorMessage(outcome.error()));
            }
            return protobuf(response.build().toByteArray());
        }
        return json(partialSuccess("rejectedLogRecords", outcome));
    }

    /** Acknowledged, not stored: said in the answer, so the exporter's logs explain it instead of failing. */
    @Operation(
            summary = "OTLP/HTTP metrics (acknowledged, not stored)",
            security = @SecurityRequirement(name = OpenApiConfig.INGESTION_KEY))
    @PostMapping("/metrics")
    public ResponseEntity<byte[]> metrics(
            @AuthenticationPrincipal IngestionPrincipal principal, HttpServletRequest request) throws IOException {
        boolean protobuf = protobuf(request);
        body(request);
        store(principal, List.of(), List.of()); // still a sign of life
        String message = "IncidentRadar does not store OTLP metrics: request metrics come from server spans";
        if (protobuf) {
            return protobuf(ExportMetricsServiceResponse.newBuilder()
                    .setPartialSuccess(ExportMetricsPartialSuccess.newBuilder().setErrorMessage(message))
                    .build()
                    .toByteArray());
        }
        return json(Map.of("partialSuccess", Map.of("errorMessage", message)));
    }

    /** Records, then a heartbeat and the deployments, stored in one batch; rejections count records only. */
    private Outcome store(IngestionPrincipal principal, List<IngestEvent> records, List<String> versions) {
        if (records.size() > MAX_RECORDS) {
            throw new ResponseStatusException(
                    HttpStatus.CONTENT_TOO_LARGE, "An export holds at most " + MAX_RECORDS + " records");
        }
        Instant now = Instant.now();
        var events = new ArrayList<>(records);
        events.add(
                new IngestEvent("heartbeat", UUID.randomUUID(), now, null, null, null, null, null, null, null, null));
        String last = ingest.lastDeploymentVersion(principal.serviceId());
        for (String version : versions) {
            if (!version.equals(last)) {
                // The same change reported by concurrent exports gets the same id: stored once.
                var id = UUID.nameUUIDFromBytes(("deploy:" + last + "->" + version).getBytes(StandardCharsets.UTF_8));
                events.add(new IngestEvent(
                        "deployment",
                        id,
                        now,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        version,
                        "service.version (OpenTelemetry)"));
                last = version;
            }
        }
        IngestResult result = ingest.ingest(principal.serviceId(), events);
        var rejected = result.rejected().stream()
                .filter(r -> r.index() < records.size())
                .toList();
        return new Outcome(
                rejected.size(), rejected.isEmpty() ? "" : rejected.getFirst().reason());
    }

    private static <T> List<String> versions(List<T> records, Function<T, Map<String, Object>> resource) {
        var versions = new LinkedHashSet<String>();
        for (T record : records) {
            String version = OtlpMapper.version(resource.apply(record));
            if (version != null) {
                versions.add(version);
            }
        }
        return List.copyOf(versions);
    }

    private static boolean protobuf(HttpServletRequest request) {
        String type = request.getContentType();
        if (type == null) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Content-Type is required");
        }
        var media = MediaType.parseMediaType(type);
        if (media.isCompatibleWith(MediaType.APPLICATION_JSON)) {
            return false;
        }
        if (media.isCompatibleWith(PROTOBUF)
                || media.isCompatibleWith(MediaType.parseMediaType("application/protobuf"))) {
            return true;
        }
        throw new ResponseStatusException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE, "OTLP/HTTP accepts application/x-protobuf or application/json");
    }

    private static byte[] body(HttpServletRequest request) throws IOException {
        InputStream in = request.getInputStream();
        if ("gzip".equalsIgnoreCase(request.getHeader("Content-Encoding"))) {
            in = new GZIPInputStream(in);
        }
        byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.CONTENT_TOO_LARGE, "Export exceeds " + MAX_BODY_BYTES + " bytes");
        }
        return body;
    }

    private static Map<String, Object> partialSuccess(String counter, Outcome outcome) {
        if (outcome.rejected() == 0) {
            return Map.of();
        }
        var partial = new LinkedHashMap<String, Object>();
        partial.put(counter, String.valueOf(outcome.rejected())); // int64: a string in OTLP JSON
        partial.put("errorMessage", outcome.error());
        return Map.of("partialSuccess", partial);
    }

    private static ResponseEntity<byte[]> protobuf(byte[] body) {
        return ResponseEntity.ok().contentType(PROTOBUF).body(body);
    }

    private ResponseEntity<byte[]> json(Object body) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsBytes(body));
    }

    private void count(IngestionPrincipal principal, String signal, int amount) {
        Counter.builder("incidentradar.ingest.otlp.records")
                .tag("service", principal.serviceName())
                .tag("signal", signal)
                .register(meters)
                .increment(amount);
    }

    @ExceptionHandler({OtlpDecoder.MalformedException.class, JacksonException.class, ZipException.class})
    ResponseEntity<Map<String, Object>> malformed(Exception e) {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(Map.of(
                        "status", 400, "title", "Bad Request", "detail", "Malformed OTLP export: " + e.getMessage()));
    }
}
