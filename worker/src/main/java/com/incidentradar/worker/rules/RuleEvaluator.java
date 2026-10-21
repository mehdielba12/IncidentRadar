package com.incidentradar.worker.rules;

import com.incidentradar.common.incident.AlertRule;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Finds the active services for which a rule's complete condition is satisfied at {@code now}. A rule
 * belongs to an organization and only looks at that organization's services; each rule is one aggregate
 * query, computed by PostgreSQL.
 */
@Component
public class RuleEvaluator {

    private final NamedParameterJdbcTemplate jdbc;

    public RuleEvaluator(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Detection> evaluate(AlertRule rule, Instant now) {
        var params = new MapSqlParameterSource()
                .addValue("now", Timestamp.from(now))
                .addValue("since", Timestamp.from(now.minusSeconds(rule.getWindowSeconds())))
                .addValue("threshold", rule.getThreshold())
                .addValue("minRequests", rule.getMinRequests())
                .addValue("organizationId", rule.getOrganizationId());

        return switch (rule.getType()) {
            case HIGH_ERROR_RATE ->
                jdbc.query("""
                    SELECT s.id, s.name, count(*) AS requests,
                           count(*) FILTER (WHERE m.http_status >= 500) AS errors
                    FROM services s
                    JOIN request_metrics m ON m.service_id = s.id AND m.ts >= :since AND m.ts < :now
                    WHERE s.active AND s.organization_id = :organizationId
                    GROUP BY s.id, s.name
                    HAVING count(*) >= :minRequests
                       AND CAST(count(*) FILTER (WHERE m.http_status >= 500) AS DOUBLE PRECISION) / count(*) > :threshold
                    """, params, (rs, i) -> {
                    long requests = rs.getLong("requests");
                    long errors = rs.getLong("errors");
                    return new Detection(
                            rs.getLong("id"),
                            rs.getString("name"),
                            json(
                                    "requests",
                                    requests,
                                    "errors",
                                    errors,
                                    "errorRate",
                                    (double) errors / requests,
                                    "threshold",
                                    rule.getThreshold(),
                                    "windowSeconds",
                                    rule.getWindowSeconds()));
                });
            case HIGH_LATENCY ->
                jdbc.query(
                        """
                    SELECT s.id, s.name, count(*) AS requests,
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY m.duration_ms) AS p95
                    FROM services s
                    JOIN request_metrics m ON m.service_id = s.id AND m.ts >= :since AND m.ts < :now
                    WHERE s.active AND s.organization_id = :organizationId
                    GROUP BY s.id, s.name
                    HAVING count(*) >= :minRequests
                       AND percentile_cont(0.95) WITHIN GROUP (ORDER BY m.duration_ms) > :threshold
                    """,
                        params,
                        (rs, i) -> new Detection(
                                rs.getLong("id"),
                                rs.getString("name"),
                                json(
                                        "requests", rs.getLong("requests"),
                                        "p95Ms", rs.getDouble("p95"),
                                        "thresholdMs", rule.getThreshold(),
                                        "windowSeconds", rule.getWindowSeconds())));
            // Only services that have sent at least one heartbeat: a service declared but never
            // started is "no data", not a lost signal.
            case SILENT_SERVICE ->
                jdbc.query("""
                    SELECT s.id, s.name, max(h.ts) AS last_heartbeat
                    FROM services s
                    JOIN heartbeats h ON h.service_id = s.id
                    WHERE s.active AND s.organization_id = :organizationId
                    GROUP BY s.id, s.name
                    HAVING max(h.ts) < CAST(:now AS timestamptz) - make_interval(secs => :threshold)
                    """, params, (rs, i) -> {
                    Instant last = rs.getTimestamp("last_heartbeat").toInstant();
                    return new Detection(
                            rs.getLong("id"),
                            rs.getString("name"),
                            json(
                                    "lastHeartbeat", last.toString(),
                                    "silentSeconds", now.getEpochSecond() - last.getEpochSecond(),
                                    "thresholdSeconds", rule.getThreshold()));
                });
            case ANOMALY -> anomalies(rule, now);
            case SLO_BURN -> burnRates(rule, now);
            case UPTIME -> uptime(rule, now);
            case CUSTOM -> custom(rule, now);
        };
    }

    /** A custom rule: one query per kind, limited to its service when it targets one. */
    private List<Detection> custom(AlertRule rule, Instant now) {
        var params = new MapSqlParameterSource()
                .addValue("now", Timestamp.from(now))
                .addValue("since", Timestamp.from(now.minusSeconds(rule.getWindowSeconds())))
                .addValue("threshold", rule.getThreshold())
                .addValue("minRequests", rule.getMinRequests())
                .addValue("organizationId", rule.getOrganizationId())
                .addValue("service", rule.getServiceId())
                .addValue("pattern", rule.getPattern())
                .addValue("like", "%" + likeEscape(rule.getPattern()) + "%")
                .addValue("level", rule.getLogLevel());
        String services = " FROM services s";
        String scope = " s.active AND s.organization_id = :organizationId"
                + " AND (CAST(:service AS BIGINT) IS NULL OR s.id = :service) ";
        String kind = rule.getCustomKind().name();
        return switch (rule.getCustomKind()) {
            case LOG_PATTERN ->
                jdbc.query(
                        "SELECT s.id, s.name, count(*) AS matches, (array_agg(l.message ORDER BY l.ts DESC))[1] AS last"
                                + services
                                + " JOIN log_events l ON l.service_id = s.id AND l.ts >= :since AND l.ts < :now"
                                + " WHERE" + scope
                                + "   AND l.message ILIKE :like ESCAPE '\\'"
                                + "   AND (CAST(:level AS TEXT) IS NULL OR l.level = 'ERROR' OR l.level = :level)"
                                + " GROUP BY s.id, s.name HAVING count(*) >= :threshold",
                        params,
                        (rs, i) -> new Detection(
                                rs.getLong("id"),
                                rs.getString("name"),
                                json(
                                        "kind", kind,
                                        "pattern", rule.getPattern(),
                                        "matches", rs.getLong("matches"),
                                        "threshold", rule.getThreshold(),
                                        "windowSeconds", rule.getWindowSeconds(),
                                        "lastMessage", clip(rs.getString("last")))));
            case ROUTE_LATENCY ->
                jdbc.query(
                        "SELECT s.id, s.name, count(*) AS requests,"
                                + " percentile_cont(0.95) WITHIN GROUP (ORDER BY m.duration_ms) AS p95"
                                + services
                                + " JOIN request_metrics m ON m.service_id = s.id AND m.ts >= :since AND m.ts < :now"
                                + "      AND m.route = :pattern"
                                + " WHERE" + scope
                                + " GROUP BY s.id, s.name HAVING count(*) >= :minRequests"
                                + "   AND percentile_cont(0.95) WITHIN GROUP (ORDER BY m.duration_ms) > :threshold",
                        params,
                        (rs, i) -> new Detection(
                                rs.getLong("id"),
                                rs.getString("name"),
                                json(
                                        "kind", kind,
                                        "route", rule.getPattern(),
                                        "requests", rs.getLong("requests"),
                                        "p95Ms", rs.getDouble("p95"),
                                        "thresholdMs", rule.getThreshold(),
                                        "windowSeconds", rule.getWindowSeconds())));
            case ROUTE_ERROR_RATE ->
                jdbc.query(
                        "SELECT s.id, s.name, count(*) AS requests,"
                                + " count(*) FILTER (WHERE m.http_status >= 500) AS errors"
                                + services
                                + " JOIN request_metrics m ON m.service_id = s.id AND m.ts >= :since AND m.ts < :now"
                                + "      AND m.route = :pattern"
                                + " WHERE" + scope
                                + " GROUP BY s.id, s.name HAVING count(*) >= :minRequests"
                                + "   AND CAST(count(*) FILTER (WHERE m.http_status >= 500) AS DOUBLE PRECISION) / count(*) > :threshold",
                        params,
                        (rs, i) -> {
                            long requests = rs.getLong("requests");
                            long errors = rs.getLong("errors");
                            return new Detection(
                                    rs.getLong("id"),
                                    rs.getString("name"),
                                    json(
                                            "kind",
                                            kind,
                                            "route",
                                            rule.getPattern(),
                                            "requests",
                                            requests,
                                            "errors",
                                            errors,
                                            "errorRate",
                                            (double) errors / requests,
                                            "threshold",
                                            rule.getThreshold(),
                                            "windowSeconds",
                                            rule.getWindowSeconds()));
                        });
            case METRIC_BELOW, METRIC_ABOVE, METRIC_DROP -> metric(rule, params, scope, kind);
            case NEW_ERROR ->
                jdbc.query(
                        "SELECT s.id, s.name, count(*) AS groups, (array_agg(g.title ORDER BY g.first_seen DESC))[1] AS title,"
                                + " bool_or(g.regressed_at >= :since) AS regression"
                                + services
                                + " JOIN error_groups g ON g.service_id = s.id AND g.status = 'UNRESOLVED'"
                                + "      AND (g.first_seen >= :since OR g.regressed_at >= :since) AND g.occurrences >= :threshold"
                                + "      AND (CAST(:pattern AS TEXT) = '' OR g.title ILIKE :like ESCAPE '\\')"
                                + " WHERE" + scope
                                + " GROUP BY s.id, s.name",
                        params,
                        (rs, i) -> new Detection(
                                rs.getLong("id"),
                                rs.getString("name"),
                                json(
                                        "kind", kind,
                                        "newErrors", rs.getLong("groups"),
                                        "title", clip(rs.getString("title")),
                                        "regression", rs.getBoolean("regression") ? 1 : 0,
                                        "windowSeconds", rule.getWindowSeconds())));
        };
    }

    /**
     * Business metrics. Only services that sent this metric in the last 7 days are considered: for them, no point in
     * the window means 0 (orders stopped), which METRIC_BELOW and METRIC_DROP must see.
     */
    private List<Detection> metric(AlertRule rule, MapSqlParameterSource params, String scope, String kind) {
        Instant now = ((Timestamp) params.getValue("now")).toInstant();
        params.addValue("dayBefore", Timestamp.from(now.minusSeconds(86_400)))
                .addValue("dayBeforeSince", Timestamp.from(now.minusSeconds(86_400 + rule.getWindowSeconds())))
                .addValue("weekAgo", Timestamp.from(now.minusSeconds(7 * 86_400)));
        String value = """
                (SELECT CASE WHEN COALESCE(d.aggregation, 'SUM') = 'AVG' THEN avg(p.value) ELSE COALESCE(sum(p.value), 0) END
                 FROM metric_points p WHERE p.service_id = s.id AND p.name = :pattern AND p.ts >= %s AND p.ts < %s)
                """;
        var rows = jdbc.queryForList(
                "SELECT s.id, s.name, "
                        + value.formatted(":since", ":now") + " AS current, "
                        + value.formatted(":dayBeforeSince", ":dayBefore") + " AS baseline"
                        + " FROM services s LEFT JOIN metric_definitions d ON d.service_id = s.id AND d.name = :pattern"
                        + " WHERE" + scope
                        + "   AND EXISTS (SELECT 1 FROM metric_points q WHERE q.service_id = s.id AND q.name = :pattern"
                        + "               AND q.ts >= :weekAgo)",
                params);
        var detections = new ArrayList<Detection>();
        for (var row : rows) {
            Double current = row.get("current") == null ? null : ((Number) row.get("current")).doubleValue();
            Double baseline = row.get("baseline") == null ? null : ((Number) row.get("baseline")).doubleValue();
            boolean triggered;
            Double drop = null;
            switch (rule.getCustomKind()) {
                case METRIC_BELOW -> triggered = (current == null ? 0 : current) < rule.getThreshold();
                case METRIC_ABOVE -> triggered = current != null && current > rule.getThreshold();
                default -> {
                    double now0 = current == null ? 0 : current;
                    triggered = baseline != null
                            && baseline >= rule.getMinRequests()
                            && baseline > 0
                            && (drop = 1 - now0 / baseline) > rule.getThreshold();
                }
            }
            if (triggered) {
                detections.add(new Detection(
                        ((Number) row.get("id")).longValue(),
                        (String) row.get("name"),
                        json(
                                "kind",
                                kind,
                                "metric",
                                rule.getPattern(),
                                "value",
                                current == null ? 0.0 : current,
                                "baseline",
                                baseline == null ? 0.0 : baseline,
                                "drop",
                                drop == null ? 0.0 : drop,
                                "threshold",
                                rule.getThreshold(),
                                "windowSeconds",
                                rule.getWindowSeconds())));
            }
        }
        return detections;
    }

    static String likeEscape(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String clip(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= 300 ? s : s.substring(0, 299) + "…";
    }

    /**
     * Services with at least one enabled uptime check whose last {@code threshold} results all failed. One incident
     * per service: several failing checks of the same service are listed in it.
     */
    private List<Detection> uptime(AlertRule rule, Instant now) {
        int failures = Math.max(1, (int) Math.round(rule.getThreshold()));
        var params = new MapSqlParameterSource()
                .addValue("now", Timestamp.from(now))
                .addValue("failures", failures)
                .addValue("organizationId", rule.getOrganizationId());
        return jdbc.query("""
                WITH recent AS (
                    SELECT c.id, c.service_id, c.name, r.ok, r.status_code, r.error,
                           row_number() OVER (PARTITION BY c.id ORDER BY r.ts DESC) AS n
                    FROM uptime_checks c
                    JOIN uptime_results r ON r.check_id = c.id
                         AND r.ts > CAST(:now AS timestamptz) - interval '1 day' AND r.ts <= :now
                    WHERE c.enabled AND c.organization_id = :organizationId
                ), failing AS (
                    SELECT id, service_id, name,
                           max(status_code) FILTER (WHERE n = 1) AS status_code,
                           max(error) FILTER (WHERE n = 1) AS error
                    FROM recent WHERE n <= :failures
                    GROUP BY id, service_id, name
                    HAVING count(*) = :failures AND bool_and(NOT ok)
                )
                SELECT s.id, s.name, count(*) AS checks, string_agg(f.name, ', ' ORDER BY f.name) AS names,
                       (array_agg(f.status_code ORDER BY f.name))[1] AS status_code,
                       (array_agg(f.error ORDER BY f.name))[1] AS error
                FROM failing f JOIN services s ON s.id = f.service_id AND s.active
                GROUP BY s.id, s.name
                """, params, (rs, i) -> {
            Integer status = (Integer) rs.getObject("status_code");
            String error = rs.getString("error");
            return new Detection(
                    rs.getLong("id"),
                    rs.getString("name"),
                    json(
                            "failingChecks",
                            rs.getLong("checks"),
                            "checks",
                            rs.getString("names"),
                            "consecutiveFailures",
                            failures,
                            "lastStatus",
                            status == null ? 0 : status,
                            "lastError",
                            error == null ? "" : error));
        });
    }

    /**
     * Multi-window burn rate (Google SRE workbook). For a service whose SLO allows a share {@code 1 - objective}
     * of failed requests, the burn rate of a window is its error rate divided by that share: at 1 the budget
     * lasts exactly the SLO period, at 14.4 two percent of a 30-day budget goes in one hour. The incident opens
     * when both the long window and its last twelfth burn faster than the threshold: the long window avoids
     * alerting on a short spike, the short one stops alerting soon after the problem is fixed.
     */
    private List<Detection> burnRates(AlertRule rule, Instant now) {
        var params = new MapSqlParameterSource()
                .addValue("now", Timestamp.from(now))
                .addValue("since", Timestamp.from(now.minusSeconds(rule.getWindowSeconds())))
                .addValue("shortSince", Timestamp.from(now.minusSeconds(rule.getWindowSeconds() / 12)))
                .addValue("threshold", rule.getThreshold())
                .addValue("minRequests", rule.getMinRequests())
                .addValue("organizationId", rule.getOrganizationId());
        return jdbc.query(
                """
                WITH w AS (
                    SELECT s.id, s.name, CAST(1 - o.objective AS DOUBLE PRECISION) AS budget,
                           count(*) AS requests,
                           count(*) FILTER (WHERE m.http_status >= 500) AS errors,
                           count(*) FILTER (WHERE m.ts >= :shortSince) AS short_requests,
                           count(*) FILTER (WHERE m.ts >= :shortSince AND m.http_status >= 500) AS short_errors
                    FROM services s
                    JOIN slos o ON o.service_id = s.id
                    JOIN request_metrics m ON m.service_id = s.id AND m.ts >= :since AND m.ts < :now
                    WHERE s.active AND s.organization_id = :organizationId
                    GROUP BY s.id, s.name, o.objective
                )
                SELECT id, name, requests, errors, short_requests, short_errors, budget,
                       CAST(errors AS DOUBLE PRECISION) / requests / budget AS burn,
                       CAST(short_errors AS DOUBLE PRECISION) / short_requests / budget AS short_burn
                FROM w
                WHERE requests >= :minRequests AND short_requests > 0
                  AND CAST(errors AS DOUBLE PRECISION) / requests / budget > :threshold
                  AND CAST(short_errors AS DOUBLE PRECISION) / short_requests / budget > :threshold
                """,
                params,
                (rs, i) -> new Detection(
                        rs.getLong("id"),
                        rs.getString("name"),
                        json(
                                "burnRate", rs.getDouble("burn"),
                                "shortBurnRate", rs.getDouble("short_burn"),
                                "objective", 1 - rs.getDouble("budget"),
                                "requests", rs.getLong("requests"),
                                "errors", rs.getLong("errors"),
                                "threshold", rule.getThreshold(),
                                "windowSeconds", rule.getWindowSeconds())));
    }

    static final int BASELINE_MINUTES = 60;
    static final int MIN_BASELINE_MINUTES = 20;
    static final int MIN_REQUESTS_PER_MINUTE = 5;
    static final double MIN_RATE_FOR_DROP = 10;

    /**
     * Statistical detection. The baseline is the previous hour, minute by minute (minutes with at least
     * {@value #MIN_REQUESTS_PER_MINUTE} requests, and at least {@value #MIN_BASELINE_MINUTES} of them):
     * mean and standard deviation of the request rate and of the p95. The current window is anomalous when
     *
     * <ul>
     *   <li>its p95 exceeds the usual p95 by more than {@code threshold} deviations and by at least 50 %, with
     *       enough requests; or
     *   <li>its request rate falls below the usual rate by more than {@code threshold} deviations and by at
     *       least half (for services usually receiving at least {@value #MIN_RATE_FOR_DROP} requests/min).
     * </ul>
     *
     * <p>The deviation used is never below 10 % of the mean, so a perfectly regular service does not alert
     * on tiny variations. Unlike fixed thresholds, this adapts to each service: 600 ms is normal for one,
     * an anomaly for another that usually answers in 100 ms.
     */
    private List<Detection> anomalies(AlertRule rule, Instant now) {
        var params = new MapSqlParameterSource()
                .addValue("now", Timestamp.from(now))
                .addValue("since", Timestamp.from(now.minusSeconds(rule.getWindowSeconds())))
                .addValue(
                        "baselineStart",
                        Timestamp.from(now.minusSeconds(rule.getWindowSeconds() + BASELINE_MINUTES * 60L)))
                .addValue("minPerMinute", MIN_REQUESTS_PER_MINUTE)
                .addValue("minMinutes", MIN_BASELINE_MINUTES)
                .addValue("organizationId", rule.getOrganizationId());
        var rows = jdbc.query("""
                WITH org_services AS (SELECT id FROM services WHERE organization_id = :organizationId AND active),
                minutes AS (
                    SELECT service_id, count(*) AS n,
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms) AS p95
                    FROM request_metrics
                    WHERE ts >= :baselineStart AND ts < :since AND service_id IN (SELECT id FROM org_services)
                    GROUP BY service_id, date_bin('1 minute', ts, TIMESTAMPTZ '2000-01-01')
                    HAVING count(*) >= :minPerMinute
                ),
                baseline AS (
                    SELECT service_id, count(*) AS minutes, avg(n) AS rate_mean, stddev_samp(n) AS rate_sd,
                           avg(p95) AS p95_mean, stddev_samp(p95) AS p95_sd
                    FROM minutes GROUP BY service_id HAVING count(*) >= :minMinutes
                ),
                current_window AS (
                    SELECT service_id, count(*) AS n,
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms) AS p95
                    FROM request_metrics
                    WHERE ts >= :since AND ts < :now AND service_id IN (SELECT id FROM org_services)
                    GROUP BY service_id
                )
                SELECT s.id, s.name, b.minutes, b.rate_mean, b.rate_sd, b.p95_mean, b.p95_sd,
                       COALESCE(c.n, 0) AS n, c.p95
                FROM services s
                JOIN baseline b ON b.service_id = s.id
                LEFT JOIN current_window c ON c.service_id = s.id
                WHERE s.active AND s.organization_id = :organizationId
                """, params, (rs, i) -> new Object[] {
            rs.getLong("id"),
            rs.getString("name"),
            rs.getDouble("rate_mean"),
            rs.getDouble("rate_sd"),
            rs.getDouble("p95_mean"),
            rs.getDouble("p95_sd"),
            rs.getLong("n"),
            rs.getObject("p95") == null ? null : rs.getDouble("p95")
        });

        double z = rule.getThreshold();
        double windowMinutes = rule.getWindowSeconds() / 60.0;
        var detections = new ArrayList<Detection>();
        for (Object[] r : rows) {
            double rateMean = (double) r[2];
            double rateSd = Math.max((double) r[3], 0.1 * rateMean);
            double p95Mean = (double) r[4];
            double p95Sd = Math.max((double) r[5], Math.max(0.1 * p95Mean, 5));
            long n = (long) r[6];
            Double p95 = (Double) r[7];
            double rate = n / windowMinutes;

            if (p95 != null && n >= rule.getMinRequests()) {
                double score = (p95 - p95Mean) / p95Sd;
                if (score > z && p95 > 1.5 * p95Mean) {
                    detections.add(new Detection(
                            (long) r[0],
                            (String) r[1],
                            json(
                                    "signal", "latency",
                                    "p95Ms", p95,
                                    "baselineP95Ms", p95Mean,
                                    "zScore", score,
                                    "threshold", z,
                                    "requests", n)));
                    continue;
                }
            }
            if (rateMean >= MIN_RATE_FOR_DROP) {
                double score = (rateMean - rate) / rateSd;
                if (score > z && rate < 0.5 * rateMean) {
                    detections.add(new Detection(
                            (long) r[0],
                            (String) r[1],
                            json(
                                    "signal", "traffic",
                                    "requestsPerMinute", rate,
                                    "baselineRequestsPerMinute", rateMean,
                                    "zScore", score,
                                    "threshold", z)));
                }
            }
        }
        return detections;
    }

    /** Builds a flat JSON object from key/value pairs (numbers and plain strings only). */
    /** JSON string content: quotes, backslashes and control characters escaped (values may come from outside). */
    static String escape(String s) {
        var out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    static String json(Object... keyValues) {
        var out = new StringBuilder("{");
        for (int i = 0; i < keyValues.length; i += 2) {
            if (i > 0) {
                out.append(',');
            }
            out.append('"').append(keyValues[i]).append("\":");
            Object value = keyValues[i + 1];
            if (value instanceof Double d) {
                out.append(String.format(Locale.ROOT, "%.4f", d));
            } else if (value instanceof Number n) {
                out.append(n);
            } else {
                out.append('"').append(escape(String.valueOf(value))).append('"');
            }
        }
        return out.append('}').toString();
    }
}
