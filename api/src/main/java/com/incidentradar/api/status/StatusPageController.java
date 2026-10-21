package com.incidentradar.api.status;

import com.incidentradar.api.ratelimit.RateLimiter;
import com.incidentradar.common.organization.OrganizationRepository;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The public status page of an organization that turned it on: each active service's current state (from its
 * open incidents) and its daily availability over 30 days, the incidents in progress and those of the last 14
 * days. Nothing else is exposed: no metrics, no logs, no people.
 */
@RestController
public class StatusPageController {

    static final int DAYS = 30;
    static final RateLimiter.Limit PER_ADDRESS = new RateLimiter.Limit(60, Duration.ofMinutes(1));

    /**
     * OPERATIONAL, DEGRADED (open warning), OUTAGE (open critical incident), or MAINTENANCE while a silence of
     * every rule covers the service (planned work, announced as such).
     */
    public record ServiceStatus(String name, String status, Double availability, List<Day> days) {}

    /** Share of requests without a 5xx that day; null without requests. */
    public record Day(LocalDate day, Double availability) {}

    public record PublicIncident(
            String serviceName,
            String ruleType,
            String severity,
            String status,
            Instant startedAt,
            Instant resolvedAt,
            /** what the team published from the war room, newest first */
            List<Update> updates) {}

    public record Update(String status, String message, Instant at) {}

    public record StatusPage(
            String organizationName,
            String status,
            Instant generatedAt,
            List<ServiceStatus> services,
            List<PublicIncident> incidents) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final OrganizationRepository organizations;
    private final RateLimiter limiter;

    public StatusPageController(
            NamedParameterJdbcTemplate jdbc, OrganizationRepository organizations, RateLimiter limiter) {
        this.jdbc = jdbc;
        this.organizations = organizations;
        this.limiter = limiter;
    }

    @Operation(
            summary = "Public status page of an organization (404 unless it is enabled)",
            security = {})
    // Not one read-only transaction: the rate limiter writes its bucket.
    @GetMapping("/api/status/{slug}")
    public ResponseEntity<StatusPage> page(@PathVariable String slug, HttpServletRequest http) {
        if (!limiter.tryAcquire("status:addr:" + http.getRemoteAddr(), PER_ADDRESS)
                .allowed()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests");
        }
        var organization = organizations
                .findByStatusPageSlug(slug)
                .filter(o -> o.isStatusPageEnabled())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Instant now = Instant.now();
        Instant since = now.truncatedTo(ChronoUnit.DAYS).minus(DAYS - 1L, ChronoUnit.DAYS);
        var params = new MapSqlParameterSource()
                .addValue("org", organization.getId())
                .addValue("since", Timestamp.from(since))
                .addValue("now", Timestamp.from(now));

        // Daily availability from the per-minute rollups (kept 35 days).
        var days = new LinkedHashMap<Long, Map<LocalDate, Double>>();
        jdbc.query("""
                SELECT m.service_id, date_trunc('day', m.minute, 'UTC') AS day, sum(m.requests) AS requests, sum(m.errors) AS errors
                FROM request_minutes m JOIN services s ON s.id = m.service_id
                WHERE s.organization_id = :org AND s.active AND m.minute >= :since
                GROUP BY 1, 2
                """, params, rs -> {
            long requests = rs.getLong("requests");
            days.computeIfAbsent(rs.getLong("service_id"), k -> new LinkedHashMap<>())
                    .put(
                            rs.getTimestamp("day")
                                    .toInstant()
                                    .atOffset(ZoneOffset.UTC)
                                    .toLocalDate(),
                            requests == 0 ? null : 1 - (double) rs.getLong("errors") / requests);
        });
        var totals = new LinkedHashMap<Long, Double>();
        jdbc.query("""
                SELECT m.service_id, sum(m.requests) AS requests, sum(m.errors) AS errors
                FROM request_minutes m JOIN services s ON s.id = m.service_id
                WHERE s.organization_id = :org AND s.active AND m.minute >= :since
                GROUP BY 1
                """, params, rs -> {
            long requests = rs.getLong("requests");
            totals.put(rs.getLong("service_id"), requests == 0 ? null : 1 - (double) rs.getLong("errors") / requests);
        });

        LocalDate first = since.atOffset(ZoneOffset.UTC).toLocalDate();
        var services = jdbc.query("""
                SELECT s.id, s.name,
                       bool_or(i.severity = 'CRITICAL') AS critical, bool_or(i.severity = 'WARNING') AS warning,
                       EXISTS (SELECT 1 FROM silences x
                               WHERE x.organization_id = s.organization_id AND (x.service_id = s.id OR x.service_id IS NULL)
                                 AND x.rule_type IS NULL AND x.cancelled_at IS NULL
                                 AND x.starts_at <= now() AND x.ends_at > now()) AS maintenance
                FROM services s LEFT JOIN incidents i ON i.service_id = s.id AND i.status <> 'RESOLVED'
                WHERE s.organization_id = :org AND s.active
                GROUP BY s.id, s.name ORDER BY s.name
                """, params, (rs, n) -> {
            long id = rs.getLong("id");
            var perDay = days.getOrDefault(id, Map.of());
            var series = IntStream.range(0, DAYS)
                    .mapToObj(i -> new Day(first.plusDays(i), perDay.get(first.plusDays(i))))
                    .toList();
            String status = rs.getBoolean("maintenance")
                    ? "MAINTENANCE"
                    : rs.getBoolean("critical") ? "OUTAGE" : rs.getBoolean("warning") ? "DEGRADED" : "OPERATIONAL";
            return new ServiceStatus(rs.getString("name"), status, totals.get(id), series);
        });

        var ids = new ArrayList<Long>();
        var incidents = jdbc.query("""
                SELECT s.name, r.type, i.severity, i.status, i.first_detected_at, i.resolved_at, i.id
                FROM incidents i JOIN services s ON s.id = i.service_id JOIN alert_rules r ON r.id = i.rule_id
                WHERE s.organization_id = :org AND s.active
                  AND (i.status <> 'RESOLVED' OR i.resolved_at > CAST(:now AS timestamptz) - interval '14 days')
                ORDER BY (i.status = 'RESOLVED'), i.first_detected_at DESC
                LIMIT 30
                """, params, (rs, n) -> {
            ids.add(rs.getLong(7));
            return new PublicIncident(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getTimestamp(5).toInstant(),
                    rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(),
                    List.of());
        });
        // The public updates of the listed incidents.
        var updates = new HashMap<Long, List<Update>>();
        if (!ids.isEmpty()) {
            jdbc.query(
                    "SELECT incident_id, status, message, created_at FROM status_updates WHERE incident_id IN (:ids)"
                            + " ORDER BY created_at DESC, id DESC",
                    new MapSqlParameterSource("ids", ids),
                    rs -> {
                        updates.computeIfAbsent(rs.getLong("incident_id"), k -> new ArrayList<>())
                                .add(new Update(
                                        rs.getString("status"),
                                        rs.getString("message"),
                                        rs.getTimestamp("created_at").toInstant()));
                    });
        }
        for (int k = 0; k < incidents.size(); k++) {
            var i = incidents.get(k);
            incidents.set(
                    k,
                    new PublicIncident(
                            i.serviceName(),
                            i.ruleType(),
                            i.severity(),
                            i.status(),
                            i.startedAt(),
                            i.resolvedAt(),
                            updates.getOrDefault(ids.get(k), List.of())));
        }

        String overall = Stream.of("OUTAGE", "DEGRADED", "MAINTENANCE")
                .filter(level -> services.stream().anyMatch(s -> s.status().equals(level)))
                .findFirst()
                .orElse("OPERATIONAL");
        // Shared caches may keep it a little: a status page is read by many, all at once during an outage.
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(30)).cachePublic())
                .body(new StatusPage(organization.getName(), overall, now, services, incidents));
    }
}
