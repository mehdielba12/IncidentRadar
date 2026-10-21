package com.incidentradar.api.report;

import com.incidentradar.api.report.WeeklyReport.Day;
import com.incidentradar.api.report.WeeklyReport.ErrorItem;
import com.incidentradar.api.report.WeeklyReport.Errors;
import com.incidentradar.api.report.WeeklyReport.Incidents;
import com.incidentradar.api.report.WeeklyReport.LongIncident;
import com.incidentradar.api.report.WeeklyReport.Named;
import com.incidentradar.api.report.WeeklyReport.Slo;
import com.incidentradar.api.report.WeeklyReport.Traffic;
import com.incidentradar.api.report.WeeklyReport.Uptime;
import com.incidentradar.api.slo.SloService;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Computes the figures of one organization's week, from the data the platform already holds. */
@Component
public class WeeklyReportBuilder {

    private final NamedParameterJdbcTemplate jdbc;
    private final SloService slos;

    public WeeklyReportBuilder(NamedParameterJdbcTemplate jdbc, SloService slos) {
        this.jdbc = jdbc;
        this.slos = slos;
    }

    /** The Monday that starts the week containing {@code day}. */
    public static LocalDate weekStart(LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /** The last complete week before {@code now}. */
    public static LocalDate lastWeek(Instant now) {
        return weekStart(now.atOffset(ZoneOffset.UTC).toLocalDate()).minusWeeks(1);
    }

    public WeeklyReport build(long organizationId, String organizationName, LocalDate weekStart, Instant now) {
        var params = params(organizationId, weekStart);
        var previousParams = params(organizationId, weekStart.minusWeeks(1));
        String incidentsScope = """
                FROM incidents i JOIN services s ON s.id = i.service_id
                WHERE s.organization_id = :org AND i.first_detected_at >= :from AND i.first_detected_at < :to
                """;

        var perDay = jdbc.query(
                """
                WITH days AS (SELECT generate_series(CAST(:from AS timestamptz), CAST(:to AS timestamptz) - interval '1 day',
                                                     interval '1 day') AS day),
                     counts AS (SELECT date_trunc('day', i.first_detected_at, 'UTC') AS day,
                                       count(*) FILTER (WHERE i.severity = 'CRITICAL') AS critical,
                                       count(*) FILTER (WHERE i.severity = 'WARNING') AS warning
                """ + incidentsScope + """
                                GROUP BY 1)
                SELECT d.day, COALESCE(c.critical, 0) AS critical, COALESCE(c.warning, 0) AS warning
                FROM days d LEFT JOIN counts c ON c.day = d.day ORDER BY d.day
                """,
                params,
                (rs, n) -> new Day(
                        rs.getTimestamp("day")
                                .toInstant()
                                .atOffset(ZoneOffset.UTC)
                                .toLocalDate(),
                        rs.getLong("critical"),
                        rs.getLong("warning")));

        var topServices = jdbc.query(
                "SELECT s.name, count(*) AS n " + incidentsScope + " GROUP BY s.name ORDER BY n DESC, s.name LIMIT 5",
                params,
                (rs, n) -> new Named(rs.getString("name"), rs.getLong("n")));
        var byRule = jdbc.query(
                "SELECT r.name, count(*) AS n "
                        + incidentsScope.replace(
                                "JOIN services s", "JOIN alert_rules r ON r.id = i.rule_id JOIN services s")
                        + " GROUP BY r.name ORDER BY n DESC, r.name LIMIT 8",
                params,
                (rs, n) -> new Named(rs.getString("name"), rs.getLong("n")));
        var longest = jdbc.query(
                "SELECT i.id, i.title, s.name, i.resolved_at IS NOT NULL AS resolved,"
                        + " EXTRACT(EPOCH FROM (COALESCE(i.resolved_at, LEAST(now(), CAST(:to AS timestamptz))) - i.first_detected_at)) AS seconds "
                        + incidentsScope + " ORDER BY seconds DESC LIMIT 3",
                params,
                (rs, n) -> new LongIncident(
                        rs.getLong("id"),
                        rs.getString("title"),
                        rs.getString("name"),
                        Math.max(0, Math.round(rs.getDouble("seconds"))),
                        rs.getBoolean("resolved")));

        var slo = slos.list(organizationId, now).stream()
                .filter(s -> s.objective() != null)
                .map(s -> new Slo(s.serviceName(), s.objective(), s.availability(), s.budgetRemaining()))
                .toList();

        var uptime = jdbc.query(
                """
                SELECT c.name, s.name AS service,
                       avg(CASE WHEN r.id IS NULL THEN NULL WHEN r.ok THEN 1.0 ELSE 0.0 END) AS availability,
                       count(*) FILTER (WHERE NOT r.ok) AS failures
                FROM uptime_checks c JOIN services s ON s.id = c.service_id
                LEFT JOIN uptime_results r ON r.check_id = c.id AND r.ts >= :from AND r.ts < :to
                WHERE c.organization_id = :org
                GROUP BY c.id, c.name, s.name ORDER BY availability NULLS LAST, c.name
                """,
                params,
                (rs, n) -> new Uptime(
                        rs.getString("name"),
                        rs.getString("service"),
                        rs.getBigDecimal("availability") == null
                                ? null
                                : rs.getBigDecimal("availability").doubleValue(),
                        rs.getLong("failures")));

        Map<String, Object> errorTotals = jdbc.queryForMap("""
                SELECT count(*) FILTER (WHERE g.first_seen >= :from AND g.first_seen < :to) AS new_groups,
                       count(*) FILTER (WHERE g.regressed_at >= :from AND g.regressed_at < :to) AS regressions,
                       (SELECT count(*) FROM log_events l JOIN services s2 ON s2.id = l.service_id
                        WHERE s2.organization_id = :org AND l.error_group_id IS NOT NULL
                          AND l.ts >= :from AND l.ts < :to) AS occurrences
                FROM error_groups g JOIN services s ON s.id = g.service_id WHERE s.organization_id = :org
                """, params);
        var topErrors = jdbc.query(
                """
                SELECT g.id, g.title, s.name AS service, count(l.id) AS n, g.first_seen >= :from AS is_new
                FROM error_groups g JOIN services s ON s.id = g.service_id
                JOIN log_events l ON l.error_group_id = g.id AND l.ts >= :from AND l.ts < :to
                WHERE s.organization_id = :org
                GROUP BY g.id, g.title, s.name, g.first_seen ORDER BY n DESC LIMIT 5
                """,
                params,
                (rs, n) -> new ErrorItem(
                        rs.getLong("id"),
                        rs.getString("title"),
                        rs.getString("service"),
                        rs.getLong("n"),
                        rs.getBoolean("is_new")));

        Map<String, Object> traffic = jdbc.queryForMap("""
                SELECT COALESCE(sum(m.requests), 0) AS requests, sum(m.errors) AS errors
                FROM request_minutes m JOIN services s ON s.id = m.service_id
                WHERE s.organization_id = :org AND m.minute >= :from AND m.minute < :to
                """, params);
        long requests = ((Number) traffic.get("requests")).longValue();
        long errorsCount = traffic.get("errors") == null ? 0 : ((Number) traffic.get("errors")).longValue();

        Long deployments = jdbc.queryForObject("""
                SELECT count(*) FROM deployments d JOIN services s ON s.id = d.service_id
                WHERE s.organization_id = :org AND d.ts >= :from AND d.ts < :to
                """, params, Long.class);

        return new WeeklyReport(
                weekStart,
                weekStart.plusDays(6),
                organizationName,
                incidents(params, incidentsScope),
                incidents(previousParams, incidentsScope),
                perDay,
                topServices,
                byRule,
                longest,
                slo,
                uptime,
                new Errors(
                        ((Number) errorTotals.get("new_groups")).longValue(),
                        ((Number) errorTotals.get("regressions")).longValue(),
                        ((Number) errorTotals.get("occurrences")).longValue(),
                        topErrors),
                new Traffic(requests, requests == 0 ? null : (double) errorsCount / requests),
                deployments == null ? 0 : deployments);
    }

    private Incidents incidents(MapSqlParameterSource params, String scope) {
        var totals = jdbc.queryForMap("""
                SELECT count(*) AS opened,
                       count(*) FILTER (WHERE i.severity = 'CRITICAL') AS critical,
                       count(*) FILTER (WHERE i.status = 'RESOLVED') AS resolved,
                       count(*) FILTER (WHERE i.status <> 'RESOLVED') AS still_open,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (i.resolved_at - i.first_detected_at)))
                           FILTER (WHERE i.resolved_at IS NOT NULL) AS mttr
                """ + scope, params);
        // Taking charge: the first assignment or move to IN_PROGRESS (same definition as the incident stats).
        Double mtta = jdbc.queryForObject("""
                SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (t.taken - i.first_detected_at)))
                FROM (SELECT e.incident_id, min(e.created_at) AS taken FROM incident_events e
                      WHERE e.type = 'ASSIGNED' OR (e.type = 'STATUS_CHANGED' AND e.payload ->> 'to' = 'IN_PROGRESS')
                      GROUP BY e.incident_id) t
                JOIN incidents i ON i.id = t.incident_id JOIN services s ON s.id = i.service_id
                WHERE s.organization_id = :org AND i.first_detected_at >= :from AND i.first_detected_at < :to
                """, params, Double.class);
        return new Incidents(
                ((Number) totals.get("opened")).longValue(),
                ((Number) totals.get("critical")).longValue(),
                ((Number) totals.get("resolved")).longValue(),
                ((Number) totals.get("still_open")).longValue(),
                mtta,
                totals.get("mttr") == null ? null : ((Number) totals.get("mttr")).doubleValue());
    }

    private static MapSqlParameterSource params(long organizationId, LocalDate weekStart) {
        return new MapSqlParameterSource("org", organizationId)
                .addValue("from", Timestamp.from(weekStart.atStartOfDay().toInstant(ZoneOffset.UTC)))
                .addValue(
                        "to",
                        Timestamp.from(weekStart.plusWeeks(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
    }
}
