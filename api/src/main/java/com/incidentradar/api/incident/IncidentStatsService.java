package com.incidentradar.api.incident;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Incident statistics of an organization over the last days: how many opened per day and severity, how fast they
 * were taken in charge and resolved (medians, less sensitive than averages to one forgotten incident), and which
 * services and rules produce them.
 */
@Service
@Transactional(readOnly = true)
public class IncidentStatsService {

    /** Opened on that day (UTC), by severity. */
    public record Day(LocalDate day, long critical, long warning) {}

    public record ServiceCount(long serviceId, String serviceName, long incidents) {}

    public record RuleCount(String ruleType, long incidents) {}

    /**
     * @param mttaSeconds median time from first detection to taking charge, null without such incidents
     * @param mttrSeconds median time from first detection to resolution, null without resolved incidents
     */
    public record Stats(
            int days,
            long opened,
            long resolved,
            long stillOpen,
            Double mttaSeconds,
            Double mttrSeconds,
            List<Day> perDay,
            List<ServiceCount> byService,
            List<RuleCount> byRule) {}

    private final NamedParameterJdbcTemplate jdbc;

    public IncidentStatsService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Stats stats(long organizationId, int days, Instant now) {
        Instant since = now.truncatedTo(ChronoUnit.DAYS).minus(days - 1L, ChronoUnit.DAYS);
        var params = new MapSqlParameterSource()
                .addValue("org", organizationId)
                .addValue("since", Timestamp.from(since))
                .addValue("now", Timestamp.from(now));
        String scope = """
                FROM incidents i JOIN services s ON s.id = i.service_id
                WHERE s.organization_id = :org AND i.first_detected_at >= :since AND i.first_detected_at < :now
                """;

        var totals = jdbc.queryForMap("""
                SELECT count(*) AS opened,
                       count(*) FILTER (WHERE i.status = 'RESOLVED') AS resolved,
                       count(*) FILTER (WHERE i.status <> 'RESOLVED') AS still_open,
                       percentile_cont(0.5) WITHIN GROUP (
                           ORDER BY EXTRACT(EPOCH FROM (i.resolved_at - i.first_detected_at)))
                           FILTER (WHERE i.resolved_at IS NOT NULL) AS mttr
                """ + scope, params);

        // Taking charge: the first assignment or move to IN_PROGRESS, whoever did it.
        Double mtta = jdbc.queryForObject("""
                SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (t.taken - i.first_detected_at)))
                FROM (SELECT e.incident_id, min(e.created_at) AS taken FROM incident_events e
                      WHERE e.type = 'ASSIGNED' OR (e.type = 'STATUS_CHANGED' AND e.payload ->> 'to' = 'IN_PROGRESS')
                      GROUP BY e.incident_id) t
                JOIN incidents i ON i.id = t.incident_id JOIN services s ON s.id = i.service_id
                WHERE s.organization_id = :org AND i.first_detected_at >= :since AND i.first_detected_at < :now
                """, params, Double.class);

        // Every day of the period, empty days included, so the chart has no gaps.
        var perDay = jdbc.query(
                """
                WITH days AS (
                    SELECT generate_series(CAST(:since AS timestamptz), CAST(:now AS timestamptz), interval '1 day') AS day
                ),
                counts AS (
                    SELECT date_trunc('day', i.first_detected_at, 'UTC') AS day,
                           count(*) FILTER (WHERE i.severity = 'CRITICAL') AS critical,
                           count(*) FILTER (WHERE i.severity = 'WARNING') AS warning
                """ + scope + """
                    GROUP BY 1
                )
                SELECT d.day, COALESCE(c.critical, 0) AS critical, COALESCE(c.warning, 0) AS warning
                FROM days d LEFT JOIN counts c ON c.day = d.day
                ORDER BY d.day
                """,
                params,
                (rs, n) -> new Day(
                        rs.getTimestamp("day")
                                .toInstant()
                                .atOffset(ZoneOffset.UTC)
                                .toLocalDate(),
                        rs.getLong("critical"),
                        rs.getLong("warning")));

        var byService = jdbc.query(
                "SELECT s.id, s.name, count(*) AS n " + scope
                        + " GROUP BY s.id, s.name ORDER BY n DESC, s.name LIMIT 8",
                params,
                (rs, n) -> new ServiceCount(rs.getLong("id"), rs.getString("name"), rs.getLong("n")));

        var byRule = jdbc.query(
                "SELECT r.type, count(*) AS n "
                        + scope.replace("JOIN services s", "JOIN alert_rules r ON r.id = i.rule_id JOIN services s")
                        + " GROUP BY r.type ORDER BY n DESC",
                params,
                (rs, n) -> new RuleCount(rs.getString("type"), rs.getLong("n")));

        return new Stats(
                days,
                ((Number) totals.get("opened")).longValue(),
                ((Number) totals.get("resolved")).longValue(),
                ((Number) totals.get("still_open")).longValue(),
                mtta,
                totals.get("mttr") == null ? null : ((Number) totals.get("mttr")).doubleValue(),
                perDay,
                byService,
                byRule);
    }
}
