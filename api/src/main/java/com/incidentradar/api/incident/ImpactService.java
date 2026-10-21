package com.incidentradar.api.incident;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Measures what an incident cost, for its post-mortem: how long it lasted and how many requests failed
 * on its service and on the services correlated with it.
 *
 * <p>The incident starts one rule window before its first detection (the window in which the condition
 * was measured) and ends at its resolution, or when its condition last held if it is still open and the
 * condition has cleared, or now.
 */
@Service
@Transactional(readOnly = true)
public class ImpactService {

    /** Requests of one service during the incident; percentiles are null without requests. */
    public record ServiceImpact(
            long serviceId,
            String serviceName,
            boolean incidentService,
            long requests,
            long failedRequests,
            Double errorRate,
            Double worstMinuteP95Ms) {}

    public record Impact(
            Instant start, Instant end, long durationSeconds, boolean ongoing, List<ServiceImpact> services) {}

    private record Bounds(
            long serviceId,
            Instant firstDetectedAt,
            Instant lastDetectedAt,
            Instant resolvedAt,
            boolean conditionActive,
            int windowSeconds) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final CorrelationService correlations;

    public ImpactService(NamedParameterJdbcTemplate jdbc, CorrelationService correlations) {
        this.jdbc = jdbc;
        this.correlations = correlations;
    }

    public Optional<Impact> measure(long incidentId, Instant now) {
        var rows = jdbc.query(
                """
                SELECT i.service_id, i.first_detected_at, i.last_detected_at, i.resolved_at, i.condition_active,
                       r.window_seconds
                FROM incidents i JOIN alert_rules r ON r.id = i.rule_id
                WHERE i.id = :id
                """,
                new MapSqlParameterSource("id", incidentId),
                (rs, n) -> new Bounds(
                        rs.getLong("service_id"),
                        rs.getTimestamp("first_detected_at").toInstant(),
                        rs.getTimestamp("last_detected_at").toInstant(),
                        Optional.ofNullable(rs.getTimestamp("resolved_at"))
                                .map(Timestamp::toInstant)
                                .orElse(null),
                        rs.getBoolean("condition_active"),
                        rs.getInt("window_seconds")));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Bounds incident = rows.getFirst();
        long serviceId = incident.serviceId();
        Instant start = incident.firstDetectedAt().minusSeconds(incident.windowSeconds());
        boolean ongoing = incident.resolvedAt() == null && incident.conditionActive();
        Instant end = incident.resolvedAt() != null ? incident.resolvedAt() : ongoing ? now : incident.lastDetectedAt();
        if (end.isBefore(start)) {
            end = start;
        }

        // The incident's service first, then the services whose incidents are linked to it.
        var serviceIds = new LinkedHashSet<Long>();
        serviceIds.add(serviceId);
        correlations.related(incidentId).stream()
                .filter(r -> !r.sameService())
                .map(CorrelationService.RelatedIncident::serviceId)
                .forEach(serviceIds::add);

        var params = new MapSqlParameterSource()
                .addValue("ids", new ArrayList<>(serviceIds))
                .addValue("from", Timestamp.from(start))
                .addValue("to", Timestamp.from(end));
        var measured = jdbc.query("""
                WITH per_minute AS (
                    SELECT service_id, date_trunc('minute', ts) AS minute, count(*) AS requests,
                           count(*) FILTER (WHERE http_status >= 500) AS failed,
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms) AS p95
                    FROM request_metrics
                    WHERE service_id IN (:ids) AND ts >= :from AND ts < :to
                    GROUP BY 1, 2
                )
                SELECT s.id, s.name, COALESCE(sum(m.requests), 0) AS requests, COALESCE(sum(m.failed), 0) AS failed,
                       max(m.p95) AS worst_p95
                FROM services s LEFT JOIN per_minute m ON m.service_id = s.id
                WHERE s.id IN (:ids)
                GROUP BY s.id, s.name
                """, params, (rs, n) -> {
            long requests = rs.getLong("requests");
            long failed = rs.getLong("failed");
            double p95 = rs.getDouble("worst_p95");
            boolean noP95 = rs.wasNull();
            long id = rs.getLong("id");
            return new ServiceImpact(
                    id,
                    rs.getString("name"),
                    id == serviceId,
                    requests,
                    failed,
                    requests == 0 ? null : (double) failed / requests,
                    noP95 ? null : p95);
        });
        var ordered = new ArrayList<ServiceImpact>();
        for (long id : serviceIds) {
            measured.stream().filter(m -> m.serviceId() == id).findFirst().ifPresent(ordered::add);
        }
        return Optional.of(new Impact(start, end, Duration.between(start, end).toSeconds(), ongoing, ordered));
    }
}
