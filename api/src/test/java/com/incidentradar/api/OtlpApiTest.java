package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.google.protobuf.ByteString;
import com.incidentradar.common.user.Role;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import io.opentelemetry.proto.resource.v1.Resource;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/** OpenTelemetry ingestion: an OTLP exporter pointed at IncidentRadar feeds requests, logs, heartbeats and deployments. */
class OtlpApiTest extends IntegrationTest {

    private static final String PROTOBUF = "application/x-protobuf";
    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";

    private String admin;
    private long catalogue;
    private String catalogueKey;

    @BeforeEach
    void service() throws Exception {
        admin = login(createUser(Role.ADMIN));
        catalogue = createService(admin, "catalogue");
        catalogueKey = createKey(admin, catalogue);
    }

    // --- builders -----------------------------------------------------------------------------------

    private static long nanos(Instant t) {
        return t.getEpochSecond() * 1_000_000_000L + t.getNano();
    }

    private static KeyValue attr(String key, String value) {
        return KeyValue.newBuilder()
                .setKey(key)
                .setValue(AnyValue.newBuilder().setStringValue(value))
                .build();
    }

    private static KeyValue attr(String key, long value) {
        return KeyValue.newBuilder()
                .setKey(key)
                .setValue(AnyValue.newBuilder().setIntValue(value))
                .build();
    }

    private static Span span(
            String traceId, String spanId, Span.SpanKind kind, String route, int status, Instant end, int ms) {
        var span = Span.newBuilder()
                .setTraceId(ByteString.copyFrom(HexFormat.of().parseHex(traceId)))
                .setSpanId(ByteString.copyFrom(HexFormat.of().parseHex(spanId)))
                .setName("GET " + route)
                .setKind(kind)
                .setStartTimeUnixNano(nanos(end.minusMillis(ms)))
                .setEndTimeUnixNano(nanos(end))
                .addAttributes(attr("http.route", route));
        if (status > 0) {
            span.addAttributes(attr("http.response.status_code", status));
        }
        return span.build();
    }

    private static byte[] traces(String version, Span... spans) {
        var resource = Resource.newBuilder().addAttributes(attr("service.name", "catalogue"));
        if (version != null) {
            resource.addAttributes(attr("service.version", version));
        }
        return ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setResource(resource)
                        .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(List.of(spans))))
                .build()
                .toByteArray();
    }

    private ResultActions export(String path, String key, String contentType, byte[] body) throws Exception {
        return mvc.perform(post("/api/ingest/otlp/v1/" + path)
                .header("X-Ingestion-Key", key)
                .contentType(contentType)
                .content(body));
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE service_id = ?", Long.class, catalogue);
    }

    // --- traces -------------------------------------------------------------------------------------

    @Test
    void serverSpansBecomeRequestsAndTheTraceIdTheirRequestId() throws Exception {
        Instant now = Instant.now();
        byte[] body = traces(
                "2.0.0",
                span(TRACE, "00f067aa0ba902b7", Span.SpanKind.SPAN_KIND_SERVER, "/api/products/{id}", 200, now, 42),
                span(TRACE, "00f067aa0ba902b8", Span.SpanKind.SPAN_KIND_SERVER, "/api/products", 503, now, 1200),
                span(TRACE, "00f067aa0ba902b9", Span.SpanKind.SPAN_KIND_CLIENT, "/x", 200, now, 5));

        byte[] response = export("traces", catalogueKey, PROTOBUF, body)
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(PROTOBUF))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();

        assertThat(ExportTraceServiceResponse.parseFrom(response).hasPartialSuccess())
                .isFalse();
        var rows = jdbc.queryForList(
                "SELECT route, http_status, duration_ms, request_id FROM request_metrics ORDER BY route");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("route", "/api/products").containsEntry("http_status", 503);
        assertThat(rows.get(0).get("duration_ms")).isEqualTo(1200);
        assertThat(rows.get(1)).containsEntry("route", "/api/products/{id}").containsEntry("request_id", TRACE);
        assertThat(count("heartbeats")).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version FROM deployments", String.class))
                .containsExactly("2.0.0");

        // The SDK retries the same export: nothing is stored twice, and the version is not a new deployment.
        export("traces", catalogueKey, PROTOBUF, body).andExpect(status().isOk());
        assertThat(count("request_metrics")).isEqualTo(2);
        assertThat(count("deployments")).isEqualTo(1);

        // A new version is a deployment.
        export(
                        "traces",
                        catalogueKey,
                        PROTOBUF,
                        traces(
                                "2.1.0",
                                span(
                                        TRACE,
                                        "00f067aa0ba902c1",
                                        Span.SpanKind.SPAN_KIND_SERVER,
                                        "/api/products",
                                        200,
                                        now,
                                        30)))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT version FROM deployments ORDER BY id", String.class))
                .containsExactly("2.0.0", "2.1.0");
    }

    @Test
    void spansOutsideTheRetentionAreReportedAsAPartialSuccess() throws Exception {
        Instant now = Instant.now();
        byte[] body = traces(
                null,
                span(TRACE, "00f067aa0ba902b7", Span.SpanKind.SPAN_KIND_SERVER, "/a", 200, now, 10),
                span(
                        TRACE,
                        "00f067aa0ba902b8",
                        Span.SpanKind.SPAN_KIND_SERVER,
                        "/b",
                        200,
                        now.minus(Duration.ofDays(30)),
                        10));

        byte[] response = export("traces", catalogueKey, PROTOBUF, body)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray();

        var partial = ExportTraceServiceResponse.parseFrom(response).getPartialSuccess();
        assertThat(partial.getRejectedSpans()).isEqualTo(1);
        assertThat(partial.getErrorMessage()).contains("retention");
        assertThat(count("request_metrics")).isEqualTo(1);
    }

    @Test
    void twoServicesOfOneTraceAppearOnTheServiceMap() throws Exception {
        long commandes = createService(admin, "commandes");
        String commandesKey = createKey(admin, commandes);
        Instant now = Instant.now();
        for (int i = 0; i < 5; i++) {
            String trace = "%032x".formatted(1000 + i);
            // commandes handles a request (300 ms) during which it calls catalogue (50 ms).
            export(
                            "traces",
                            commandesKey,
                            PROTOBUF,
                            traces(
                                    null,
                                    span(
                                            trace,
                                            "000000000000000" + i,
                                            Span.SpanKind.SPAN_KIND_SERVER,
                                            "/orders",
                                            200,
                                            now,
                                            300)))
                    .andExpect(status().isOk());
            export(
                            "traces",
                            catalogueKey,
                            PROTOBUF,
                            traces(
                                    null,
                                    span(
                                            trace,
                                            "00000000000000a" + i,
                                            Span.SpanKind.SPAN_KIND_SERVER,
                                            "/api/products",
                                            200,
                                            now.minusMillis(100),
                                            50)))
                    .andExpect(status().isOk());
        }

        mvc.perform(get("/api/topology").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].callerId").value(commandes))
                .andExpect(jsonPath("$[0].calleeId").value(catalogue))
                .andExpect(jsonPath("$[0].calls").value(5));
    }

    // --- logs ---------------------------------------------------------------------------------------

    @Test
    void jsonLogsAreStoredFromInfoUpWithTheirTraceId() throws Exception {
        long t = nanos(Instant.now());
        String body = """
                {"resourceLogs": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "catalogue"}}]},
                  "scopeLogs": [{"logRecords": [
                    {"timeUnixNano": "%d", "severityNumber": 17, "body": {"stringValue": "Payment failed"}, "traceId": "%s", "spanId": "00f067aa0ba902b7"},
                    {"timeUnixNano": "%d", "severityText": "WARNING", "body": {"stringValue": "Slow query"}},
                    {"timeUnixNano": "%d", "severityNumber": "SEVERITY_NUMBER_INFO", "body": {"stringValue": "Started"}},
                    {"timeUnixNano": "%d", "severityNumber": 5, "body": {"stringValue": "debug noise"}}
                  ]}]}]}
                """.formatted(t, TRACE.toUpperCase(), t + 1, t + 2, t + 3);

        // Authorization: Bearer, for exporters that only set that header.
        mvc.perform(post("/api/ingest/otlp/v1/logs")
                        .header(AUTHORIZATION, "Bearer " + catalogueKey)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.partialSuccess").doesNotExist());

        var logs = jdbc.queryForList("SELECT level, message, request_id FROM log_events ORDER BY ts");
        assertThat(logs).extracting(r -> r.get("level")).containsExactly("ERROR", "WARN", "INFO");
        assertThat(logs.getFirst()).containsEntry("request_id", TRACE);
        mvc.perform(get("/api/logs?requestId=" + TRACE).header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.items[0].message").value("Payment failed"));
    }

    @Test
    void gzipProtobufLogsAreAccepted() throws Exception {
        byte[] body = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder()
                        .addScopeLogs(ScopeLogs.newBuilder()
                                .addLogRecords(LogRecord.newBuilder()
                                        .setTimeUnixNano(nanos(Instant.now()))
                                        .setSeverityNumberValue(13)
                                        .setBody(AnyValue.newBuilder().setStringValue("Retrying")))))
                .build()
                .toByteArray();
        var gzipped = new ByteArrayOutputStream();
        try (var out = new GZIPOutputStream(gzipped)) {
            out.write(body);
        }

        mvc.perform(post("/api/ingest/otlp/v1/logs")
                        .header("X-Ingestion-Key", catalogueKey)
                        .header("Content-Encoding", "gzip")
                        .contentType(PROTOBUF)
                        .content(gzipped.toByteArray()))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT message FROM log_events", String.class))
                .containsExactly("Retrying");
    }

    // --- errors -------------------------------------------------------------------------------------

    @Test
    void exportsAreAuthenticatedAndValidated() throws Exception {
        byte[] body = traces(null);
        export("traces", "ir_unknown1_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", PROTOBUF, body)
                .andExpect(status().isUnauthorized());
        export("traces", catalogueKey, PROTOBUF, new byte[] {(byte) 0xff, 0x01, 0x02})
                .andExpect(status().isBadRequest());
        export("traces", catalogueKey, "application/json", "{\"resourceSpans\": 3}".getBytes())
                .andExpect(status().isBadRequest());
        export("traces", catalogueKey, "text/plain", body).andExpect(status().isUnsupportedMediaType());
        // A user session is not an ingestion key.
        mvc.perform(post("/api/ingest/otlp/v1/traces")
                        .header(AUTHORIZATION, admin)
                        .contentType(PROTOBUF)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void metricsAreAcknowledgedWithAnExplanation() throws Exception {
        export("metrics", catalogueKey, "application/json", "{}".getBytes())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.partialSuccess.errorMessage").value(containsString("server spans")));
        assertThat(count("heartbeats")).isEqualTo(1);
    }
}
