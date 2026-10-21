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
        };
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
                out.append('"').append(value).append('"');
            }
        }
        return out.append('}').toString();
    }
}
