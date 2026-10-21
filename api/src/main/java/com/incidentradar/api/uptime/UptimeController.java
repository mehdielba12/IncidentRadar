package com.incidentradar.api.uptime;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Uptime checks: URLs the worker calls from outside, like a visitor. Everyone in the organization sees them;
 * developers and administrators manage them. Results are summarised here (state, availability, latency).
 */
@RestController
@RequestMapping("/api/uptime")
public class UptimeController {

    /** Results kept for the small latency strip of each check. */
    static final int RECENT = 30;

    public record CheckRequest(
            @NotNull Long serviceId,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 500) String url,
            @Pattern(regexp = "GET|HEAD") String method,
            @Min(100) @Max(599) Integer expectedStatus,
            @Size(max = 200) String keyword,
            @Min(30) @Max(3600) Integer intervalSeconds,
            @Min(500) @Max(30000) Integer timeoutMs,
            Boolean enabled) {}

    public record Point(Instant time, boolean ok, Integer statusCode, Integer latencyMs, String error) {}

    /**
     * @param state UP (last result succeeded), DOWN (failed) or PENDING (never ran yet)
     */
    public record Check(
            long id,
            long serviceId,
            String serviceName,
            String name,
            String url,
            String method,
            Integer expectedStatus,
            String keyword,
            int intervalSeconds,
            int timeoutMs,
            boolean enabled,
            Instant createdAt,
            String state,
            Point last,
            Double availability24h,
            Double availability7d,
            Double averageLatency24h,
            Instant downSince,
            List<Point> recent) {}

    public record Bucket(Instant time, int checks, int failures, Double averageLatencyMs, Integer maxLatencyMs) {}

    public record History(int hours, int bucketMinutes, List<Bucket> buckets, List<Point> failures) {}

    private final NamedParameterJdbcTemplate jdbc;

    public UptimeController(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<Check> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return checks(user.organizationId(), null);
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public Check get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return checks(user.organizationId(), id).stream().findFirst().orElseThrow(UptimeController::notFound);
    }

    /** Availability and latency per bucket (5 min over 24 h, 1 h over 7 days), and the failures of the period. */
    @GetMapping("/{id}/history")
    @Transactional(readOnly = true)
    public History history(
            @PathVariable long id,
            @RequestParam(defaultValue = "24") @Min(1) @Max(168) int hours,
            @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user);
        int bucketMinutes = hours <= 24 ? 5 : 60;
        var params =
                new MapSqlParameterSource("id", id).addValue("hours", hours).addValue("bucket", bucketMinutes * 60);
        var buckets = jdbc.query(
                """
                SELECT to_timestamp(floor(extract(epoch FROM ts) / :bucket) * :bucket) AS bucket,
                       count(*) AS checks, count(*) FILTER (WHERE NOT ok) AS failures,
                       avg(latency_ms) FILTER (WHERE ok) AS avg_latency, max(latency_ms) FILTER (WHERE ok) AS max_latency
                FROM uptime_results
                WHERE check_id = :id AND ts > now() - make_interval(hours => :hours)
                GROUP BY 1 ORDER BY 1
                """,
                params,
                (rs, n) -> new Bucket(
                        rs.getTimestamp("bucket").toInstant(),
                        rs.getInt("checks"),
                        rs.getInt("failures"),
                        ratio(rs, "avg_latency"),
                        (Integer) rs.getObject("max_latency")));
        var failures = jdbc.query("""
                SELECT ts, ok, status_code, latency_ms, error FROM uptime_results
                WHERE check_id = :id AND NOT ok AND ts > now() - make_interval(hours => :hours)
                ORDER BY ts DESC LIMIT 50
                """, params, (rs, n) -> point(rs));
        return new History(hours, bucketMinutes, buckets, failures);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Check create(@Valid @RequestBody CheckRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        var params = validated(request, user);
        long id;
        try {
            id = jdbc.queryForObject("""
                    INSERT INTO uptime_checks (organization_id, service_id, name, url, method, expected_status, keyword,
                                               interval_seconds, timeout_ms, enabled)
                    VALUES (:org, :service, :name, :url, :method, :expected, :keyword, :interval, :timeout, :enabled)
                    RETURNING id
                    """, params, Long.class);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A check with this name already exists");
        }
        return get(id, user);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Check update(
            @PathVariable long id,
            @Valid @RequestBody CheckRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var params = validated(request, user).addValue("id", id);
        int updated;
        try {
            // A changed check runs again at once (last_run_at reset).
            updated = jdbc.update("""
                    UPDATE uptime_checks SET service_id = :service, name = :name, url = :url, method = :method,
                           expected_status = :expected, keyword = :keyword, interval_seconds = :interval,
                           timeout_ms = :timeout, enabled = :enabled, last_run_at = NULL
                    WHERE id = :id AND organization_id = :org
                    """, params);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A check with this name already exists");
        }
        if (updated == 0) {
            throw notFound();
        }
        return get(id, user);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public void delete(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        int deleted = jdbc.update(
                "DELETE FROM uptime_checks WHERE id = :id AND organization_id = :org",
                new MapSqlParameterSource("id", id).addValue("org", user.organizationId()));
        if (deleted == 0) {
            throw notFound();
        }
    }

    private MapSqlParameterSource validated(CheckRequest request, AuthenticatedUser user) {
        URI uri;
        try {
            uri = URI.create(request.url().strip());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid URL");
        }
        if (uri.getHost() == null
                || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getUserInfo() != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "The URL must be http(s), with a host, without credentials");
        }
        boolean serviceInOrganization = !jdbc.queryForList(
                        "SELECT id FROM services WHERE id = :id AND organization_id = :org",
                        new MapSqlParameterSource("id", request.serviceId()).addValue("org", user.organizationId()),
                        Long.class)
                .isEmpty();
        if (!serviceInOrganization) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
        }
        String method = request.method() == null ? "GET" : request.method();
        String keyword = request.keyword() == null ? "" : request.keyword().strip();
        if ("HEAD".equals(method) && !keyword.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "A HEAD request has no body to search a keyword in");
        }
        return new MapSqlParameterSource()
                .addValue("org", user.organizationId())
                .addValue("service", request.serviceId())
                .addValue("name", request.name().strip())
                .addValue("url", uri.toString())
                .addValue("method", method)
                .addValue("expected", request.expectedStatus())
                .addValue("keyword", keyword)
                .addValue("interval", request.intervalSeconds() == null ? 60 : request.intervalSeconds())
                .addValue("timeout", request.timeoutMs() == null ? 5000 : request.timeoutMs())
                .addValue("enabled", request.enabled() == null || request.enabled());
    }

    private List<Check> checks(long organizationId, Long id) {
        var params = new MapSqlParameterSource("org", organizationId).addValue("id", id);
        // The recent results of every listed check, newest first.
        Map<Long, List<Point>> recent = new HashMap<>();
        jdbc.query("""
                SELECT check_id, ts, ok, status_code, latency_ms, error FROM (
                    SELECT r.*, row_number() OVER (PARTITION BY r.check_id ORDER BY r.ts DESC) AS n
                    FROM uptime_results r JOIN uptime_checks c ON c.id = r.check_id
                    WHERE c.organization_id = :org AND (CAST(:id AS BIGINT) IS NULL OR c.id = :id)
                      AND r.ts > now() - interval '1 day'
                ) x WHERE n <= :recent ORDER BY check_id, ts DESC
                """, params.addValue("recent", RECENT), rs -> {
            recent.computeIfAbsent(rs.getLong("check_id"), k -> new ArrayList<>())
                    .add(point(rs));
        });
        return jdbc.query("""
                SELECT c.*, s.name AS service_name,
                       (SELECT avg(CASE WHEN ok THEN 1.0 ELSE 0.0 END) FROM uptime_results
                        WHERE check_id = c.id AND ts > now() - interval '1 day') AS availability_24h,
                       (SELECT avg(CASE WHEN ok THEN 1.0 ELSE 0.0 END) FROM uptime_results
                        WHERE check_id = c.id AND ts > now() - interval '7 days') AS availability_7d,
                       (SELECT avg(latency_ms) FROM uptime_results
                        WHERE check_id = c.id AND ok AND ts > now() - interval '1 day') AS latency_24h,
                       (SELECT min(r.ts) FROM uptime_results r
                        WHERE r.check_id = c.id AND NOT r.ok
                          AND r.ts > COALESCE((SELECT max(ts) FROM uptime_results WHERE check_id = c.id AND ok),
                                              '-infinity')) AS down_since
                FROM uptime_checks c JOIN services s ON s.id = c.service_id
                WHERE c.organization_id = :org AND (CAST(:id AS BIGINT) IS NULL OR c.id = :id)
                ORDER BY c.name
                """, params, (rs, n) -> {
            var points = recent.getOrDefault(rs.getLong("id"), List.of());
            Point last = points.isEmpty() ? null : points.getFirst();
            String state = last == null ? "PENDING" : last.ok() ? "UP" : "DOWN";
            Timestamp downSince = rs.getTimestamp("down_since");
            return new Check(
                    rs.getLong("id"),
                    rs.getLong("service_id"),
                    rs.getString("service_name"),
                    rs.getString("name"),
                    rs.getString("url"),
                    rs.getString("method"),
                    (Integer) rs.getObject("expected_status"),
                    rs.getString("keyword"),
                    rs.getInt("interval_seconds"),
                    rs.getInt("timeout_ms"),
                    rs.getBoolean("enabled"),
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getBoolean("enabled") ? state : "PAUSED",
                    last,
                    ratio(rs, "availability_24h"),
                    ratio(rs, "availability_7d"),
                    ratio(rs, "latency_24h"),
                    "DOWN".equals(state) && downSince != null ? downSince.toInstant() : null,
                    points.reversed());
        });
    }

    private static Double ratio(ResultSet rs, String column) throws SQLException {
        var value = rs.getBigDecimal(column);
        return value == null ? null : value.doubleValue();
    }

    private static Point point(ResultSet rs) throws SQLException {
        return new Point(
                rs.getTimestamp("ts").toInstant(),
                rs.getBoolean("ok"),
                (Integer) rs.getObject("status_code"),
                (Integer) rs.getObject("latency_ms"),
                rs.getString("error"));
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Uptime check not found");
    }
}
