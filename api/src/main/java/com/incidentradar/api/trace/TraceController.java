package com.incidentradar.api.trace;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.logs.LogDtos.LogEntry;
import com.incidentradar.api.metrics.TimeRange;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Traces, rebuilt from the requests that share a request id (X-Request-Id with the IncidentRadar client, the trace
 * id with OpenTelemetry): each service's measured request is a span, nested under the request of another service
 * that encloses it (the same rule as the service map). Works without storing anything more than the metrics.
 */
@RestController
@RequestMapping("/api/traces")
public class TraceController {

    /** One trace in a list: its time span, services, slowest request and failures. */
    public record TraceSummary(
            String requestId,
            Instant startedAt,
            long durationMs,
            int spans,
            List<String> services,
            String rootService,
            String rootRoute,
            int errors) {}

    /**
     * @param parentId     the enclosing span, null for the root(s)
     * @param startOffsetMs from the trace's start
     */
    public record Span(
            long id,
            Long parentId,
            int depth,
            long serviceId,
            String serviceName,
            String route,
            int status,
            long startOffsetMs,
            long durationMs) {}

    public record Trace(String requestId, Instant startedAt, long durationMs, List<Span> spans, List<LogEntry> logs) {}

    static final Duration MAX_PERIOD = Duration.ofDays(1);

    private final NamedParameterJdbcTemplate jdbc;

    public TraceController(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The slowest (or most recent) traces of the period, optionally for one service or with failures only. */
    @GetMapping
    @Transactional(readOnly = true)
    public List<TraceSummary> list(
            @RequestParam(required = false) Long serviceId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean errorsOnly,
            @RequestParam(defaultValue = "0") @Min(0) @Max(3_600_000) long minDurationMs,
            @RequestParam(defaultValue = "slowest") @Pattern(regexp = "slowest|recent") String sort,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var range = TimeRange.of(from, to);
        if (range.duration().compareTo(MAX_PERIOD) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The period cannot exceed 24 hours");
        }
        var params = new MapSqlParameterSource()
                .addValue("org", user.organizationId())
                .addValue("from", Timestamp.from(range.from()))
                .addValue("to", Timestamp.from(range.to()))
                .addValue("serviceId", serviceId)
                .addValue("errorsOnly", errorsOnly)
                .addValue("min", minDurationMs);
        return jdbc.query(
                """
                WITH r AS (
                    SELECT m.request_id, m.service_id, s.name AS service, m.route, m.http_status, m.duration_ms,
                           m.ts - make_interval(secs => m.duration_ms / 1000.0) AS started, m.ts AS ended
                    FROM request_metrics m JOIN services s ON s.id = m.service_id
                    WHERE s.organization_id = :org AND m.request_id IS NOT NULL AND m.ts >= :from AND m.ts < :to
                      AND (CAST(:serviceId AS BIGINT) IS NULL OR m.request_id IN (
                          SELECT request_id FROM request_metrics
                          WHERE service_id = :serviceId AND ts >= :from AND ts < :to AND request_id IS NOT NULL))
                )
                SELECT request_id, min(started) AS started,
                       CAST(EXTRACT(EPOCH FROM (max(ended) - min(started))) * 1000 AS BIGINT) AS duration_ms,
                       count(*) AS spans, array_agg(DISTINCT service) AS services,
                       (array_agg(service ORDER BY duration_ms DESC))[1] AS root_service,
                       (array_agg(route ORDER BY duration_ms DESC))[1] AS root_route,
                       count(*) FILTER (WHERE http_status >= 500) AS errors
                FROM r GROUP BY request_id
                HAVING (NOT :errorsOnly OR count(*) FILTER (WHERE http_status >= 500) > 0)
                   AND max(duration_ms) >= :min
                ORDER BY %s
                LIMIT 50
                """.formatted("recent".equals(sort) ? "max(ended) DESC" : "max(duration_ms) DESC, max(ended) DESC"),
                params,
                (rs, n) -> new TraceSummary(
                        rs.getString("request_id"),
                        rs.getTimestamp("started").toInstant(),
                        rs.getLong("duration_ms"),
                        rs.getInt("spans"),
                        Arrays.stream((String[]) rs.getArray("services").getArray())
                                .sorted()
                                .toList(),
                        rs.getString("root_service"),
                        rs.getString("root_route"),
                        rs.getInt("errors")));
    }

    private record Row(
            long id, long serviceId, String service, String route, int status, Instant started, long durationMs) {
        Instant ended() {
            return started.plusMillis(durationMs);
        }
    }

    @GetMapping("/{requestId}")
    @Transactional(readOnly = true)
    public Trace get(@PathVariable String requestId, @AuthenticationPrincipal AuthenticatedUser user) {
        var params = new MapSqlParameterSource("id", requestId).addValue("org", user.organizationId());
        var rows = jdbc.query(
                """
                SELECT m.id, m.service_id, s.name, m.route, m.http_status, m.duration_ms,
                       m.ts - make_interval(secs => m.duration_ms / 1000.0) AS started
                FROM request_metrics m JOIN services s ON s.id = m.service_id
                WHERE m.request_id = :id AND s.organization_id = :org
                ORDER BY started, m.duration_ms DESC
                LIMIT 500
                """,
                params,
                (rs, n) -> new Row(
                        rs.getLong("id"),
                        rs.getLong("service_id"),
                        rs.getString("name"),
                        rs.getString("route"),
                        rs.getInt("http_status"),
                        rs.getTimestamp("started").toInstant(),
                        rs.getLong("duration_ms")));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Trace not found");
        }
        Instant start =
                rows.stream().map(Row::started).min(Comparator.naturalOrder()).orElseThrow();
        Instant end =
                rows.stream().map(Row::ended).max(Comparator.naturalOrder()).orElseThrow();
        var spans = nest(rows, start);

        var logs = jdbc.query(
                """
                SELECT l.id, l.service_id, s.name, l.event_id, l.ts, l.level, l.message, l.request_id, l.received_at
                FROM log_events l JOIN services s ON s.id = l.service_id
                WHERE l.request_id = :id AND s.organization_id = :org
                ORDER BY l.ts, l.id LIMIT 200
                """,
                params,
                (rs, n) -> new LogEntry(
                        rs.getLong("id"),
                        rs.getLong("service_id"),
                        rs.getString("name"),
                        rs.getObject("event_id", UUID.class),
                        rs.getTimestamp("ts").toInstant(),
                        rs.getString("level"),
                        rs.getString("message"),
                        rs.getString("request_id"),
                        rs.getTimestamp("received_at").toInstant()));
        return new Trace(requestId, start, Duration.between(start, end).toMillis(), spans, logs);
    }

    /**
     * Each span's parent is the shortest span of another service that encloses it (started before, ended after):
     * with gateway → orders → catalogue, catalogue nests under orders, not under the gateway. The order is a
     * depth-first walk, as a waterfall reads.
     */
    static List<Span> nest(List<Row> rows, Instant start) {
        var parents = new HashMap<Long, Row>();
        for (var row : rows) {
            rows.stream()
                    .filter(o -> o.serviceId() != row.serviceId()
                            && !o.started().isAfter(row.started())
                            && !o.ended().isBefore(row.ended())
                            // strictly longer, or as long and earlier in the table: never a cycle
                            && (o.durationMs() > row.durationMs()
                                    || (o.durationMs() == row.durationMs() && o.id() < row.id())))
                    .min(Comparator.comparingLong(Row::durationMs)
                            .thenComparing(Row::started, Comparator.reverseOrder()))
                    .ifPresent(parent -> parents.put(row.id(), parent));
        }
        var out = new ArrayList<Span>();
        rows.stream()
                .filter(r -> !parents.containsKey(r.id()))
                .forEach(root -> walk(root, 0, rows, parents, start, out));
        return out;
    }

    private static void walk(
            Row row, int depth, List<Row> rows, Map<Long, Row> parents, Instant start, List<Span> out) {
        Row parent = parents.get(row.id());
        out.add(new Span(
                row.id(),
                parent == null ? null : parent.id(),
                depth,
                row.serviceId(),
                row.service(),
                row.route(),
                row.status(),
                Duration.between(start, row.started()).toMillis(),
                row.durationMs()));
        rows.stream()
                .filter(child -> parents.get(child.id()) == row)
                .forEach(child -> walk(child, depth + 1, rows, parents, start, out));
    }
}
