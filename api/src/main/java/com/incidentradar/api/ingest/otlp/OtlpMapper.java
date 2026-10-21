package com.incidentradar.api.ingest.otlp;

import com.incidentradar.api.ingest.IngestDtos.IngestEvent;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Turns OTLP records into IncidentRadar events, so they go through the same validation and storage as the
 * native API.
 *
 * <ul>
 *   <li>A <b>server span</b> is one request handled by the service: route from {@code http.route} (or the span
 *       name, {@code GET /api/orders/{id}}), status from {@code http.response.status_code}, duration from its
 *       start and end. Its <b>trace id becomes the request id</b>: services of one trace share it, so the service
 *       map and cross-service correlation work with OpenTelemetry as with the IncidentRadar client. Other spans
 *       (client, internal…) are not stored.
 *   <li>A <b>log record</b> keeps its time, level ({@code severity_number}, or its text), body and trace id.
 * </ul>
 *
 * <p>Event ids are derived from the record (trace and span ids, or the log's content), so an export retried by
 * the SDK is stored once.
 */
final class OtlpMapper {

    private OtlpMapper() {}

    private static final Pattern METHOD_AND_ROUTE = Pattern.compile("^[A-Z]+ (/\\S*)$");
    private static final Pattern METHOD_ONLY = Pattern.compile("^[A-Z]+$");
    private static final List<String> LEVELS = List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");

    static List<IngestEvent> requests(List<OtlpRecords.Span> spans) {
        return spans.stream()
                .filter(s -> s.kind() == OtlpRecords.SPAN_KIND_SERVER)
                .map(OtlpMapper::request)
                .toList();
    }

    static IngestEvent request(OtlpRecords.Span s) {
        long durationNanos = Math.max(0, s.endNanos() - s.startNanos());
        return new IngestEvent(
                "request",
                UUID.nameUUIDFromBytes(("span:" + s.traceId() + ":" + s.spanId()).getBytes(StandardCharsets.UTF_8)),
                instant(s.endNanos()),
                null,
                null,
                requestId(s.traceId()),
                route(s),
                status(s),
                (int) Math.min(durationNanos / 1_000_000, Integer.MAX_VALUE),
                null,
                null);
    }

    /** Matched route only: raw paths would put ids in the data. */
    static String route(OtlpRecords.Span s) {
        String route;
        if (s.attributes().get("http.route") instanceof String r && r.startsWith("/")) {
            route = r;
        } else {
            var m = METHOD_AND_ROUTE.matcher(s.name());
            if (m.matches()) {
                route = m.group(1);
            } else if (METHOD_ONLY.matcher(s.name()).matches()) {
                route = "/(unmatched)"; // an HTTP request that matched no route, a 404 usually
            } else {
                route = "/" + s.name().replaceFirst("^/+", ""); // gRPC: /package.Service/Method
            }
        }
        return route.length() > 200 ? route.substring(0, 200) : route;
    }

    static int status(OtlpRecords.Span s) {
        Object code = s.attributes()
                .getOrDefault("http.response.status_code", s.attributes().get("http.status_code"));
        if (code instanceof Number n) {
            return n.intValue();
        }
        if (code instanceof String text && text.matches("\\d{3}")) {
            return Integer.parseInt(text);
        }
        return s.statusCode() == OtlpRecords.STATUS_CODE_ERROR ? 500 : 200;
    }

    /**
     * @param minLevel records below it are left out ({@code INFO} by default: debug output would flood the
     *                 database and the log search)
     */
    static List<IngestEvent> logs(List<OtlpRecords.Log> logs, String minLevel, Instant now) {
        int min = LEVELS.indexOf(minLevel.toUpperCase(Locale.ROOT));
        return logs.stream()
                .filter(l -> !l.body().isBlank())
                .filter(l -> LEVELS.indexOf(level(l)) >= min)
                .map(l -> log(l, now))
                .toList();
    }

    static IngestEvent log(OtlpRecords.Log l, Instant now) {
        long nanos = l.timeNanos() > 0 ? l.timeNanos() : l.observedNanos();
        String level = level(l);
        String body = l.body().length() > 8192 ? l.body().substring(0, 8192) : l.body();
        String identity = String.join(
                "\u0000", String.valueOf(nanos), l.traceId(), l.spanId(), level, Objects.toString(l.body()));
        return new IngestEvent(
                "log",
                UUID.nameUUIDFromBytes(("log:" + identity).getBytes(StandardCharsets.UTF_8)),
                nanos > 0 ? instant(nanos) : now,
                level,
                body,
                requestId(l.traceId()),
                null,
                null,
                null,
                null,
                null,
                attribute(l.attributes(), "exception.type"),
                attribute(l.attributes(), "exception.stacktrace"));
    }

    /** OTLP severity numbers: 1-4 trace, 5-8 debug, 9-12 info, 13-16 warn, 17-24 error and fatal. */
    static String level(OtlpRecords.Log l) {
        int n = l.severityNumber();
        if (n >= 1 && n <= 24) {
            return LEVELS.get(Math.min((n - 1) / 4, 4));
        }
        return switch (l.severityText().strip().toUpperCase(Locale.ROOT)) {
            case "TRACE", "FINEST", "FINER" -> "TRACE";
            case "DEBUG", "FINE", "CONFIG" -> "DEBUG";
            case "WARN", "WARNING" -> "WARN";
            case "ERROR", "SEVERE", "FATAL", "CRITICAL", "ALERT", "EMERGENCY" -> "ERROR";
            default -> "INFO";
        };
    }

    /** {@code service.version} of the exporting process, if it says. */
    static String version(Map<String, Object> resource) {
        return resource.get("service.version") instanceof String v && !v.isBlank() && v.length() <= 100 ? v : null;
    }

    /** A text attribute (exception.type, exception.stacktrace…), or null. */
    static String attribute(Map<String, Object> attributes, String key) {
        return attributes != null && attributes.get(key) instanceof String v && !v.isBlank() ? v : null;
    }

    private static String requestId(String traceId) {
        return traceId.isEmpty() || traceId.chars().allMatch(c -> c == '0') ? null : traceId;
    }

    private static Instant instant(long epochNanos) {
        return Instant.ofEpochSecond(
                Long.divideUnsigned(epochNanos, 1_000_000_000L), Long.remainderUnsigned(epochNanos, 1_000_000_000L));
    }
}
