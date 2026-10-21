package com.incidentradar.api.slo;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.LongStream;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Service level objectives and their error budgets.
 *
 * <p>An objective of 99.5 % over 28 days allows 0.5 % of the requests of those 28 days to fail with a
 * 5xx: that allowance is the error budget. Its remaining share is {@code 1 - errorRate / (1 - objective)}
 * over the window: 100 % without errors, 0 % when the objective is exactly met, negative when it is
 * missed. The window is read from the per-minute rollups (kept 35 days); the burn rate of the last hour
 * from the raw requests, which are fresher.
 */
@Service
@Transactional(readOnly = true)
public class SloService {

    /**
     * @param objective        null when the service has no SLO
     * @param availability     share of requests without a 5xx over the window; null without requests
     * @param budgetRemaining  remaining share of the error budget (negative once exhausted); null without requests
     * @param burnRateLastHour how fast the budget burned during the last hour (1 = at the sustainable pace)
     */
    public record SloStatus(
            long serviceId,
            String serviceName,
            Double objective,
            int windowDays,
            long requests,
            long errors,
            Double availability,
            Double budgetRemaining,
            Double burnRateLastHour) {}

    public record BudgetPoint(Instant time, Double budgetRemaining) {}

    private final NamedParameterJdbcTemplate jdbc;

    public SloService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<SloStatus> list(long organizationId, Instant now) {
        return jdbc.query(
                """
                SELECT s.id, s.name, o.objective, COALESCE(o.window_days, 28) AS window_days,
                       COALESCE(w.requests, 0) AS requests, COALESCE(w.errors, 0) AS errors,
                       h.requests AS hour_requests, h.errors AS hour_errors
                FROM services s
                LEFT JOIN slos o ON o.service_id = s.id
                LEFT JOIN LATERAL (
                    SELECT sum(requests) AS requests, sum(errors) AS errors FROM request_minutes m
                    WHERE m.service_id = s.id
                      AND m.minute >= CAST(:now AS timestamptz) - make_interval(days => COALESCE(o.window_days, 28))
                ) w ON TRUE
                LEFT JOIN LATERAL (
                    SELECT count(*) AS requests, count(*) FILTER (WHERE r.http_status >= 500) AS errors
                    FROM request_metrics r
                    WHERE r.service_id = s.id AND r.ts >= :hourAgo AND r.ts < :now
                ) h ON o.objective IS NOT NULL
                WHERE s.active AND s.organization_id = :organizationId
                ORDER BY o.objective IS NULL, s.name
                """,
                new MapSqlParameterSource()
                        .addValue("organizationId", organizationId)
                        .addValue("now", Timestamp.from(now))
                        .addValue("hourAgo", Timestamp.from(now.minus(Duration.ofHours(1)))),
                (rs, i) -> {
                    double objective = rs.getDouble("objective");
                    Double slo = rs.wasNull() ? null : objective;
                    long requests = rs.getLong("requests");
                    long errors = rs.getLong("errors");
                    long hourRequests = rs.getLong("hour_requests");
                    long hourErrors = rs.getLong("hour_errors");
                    Double availability = requests == 0 ? null : 1 - (double) errors / requests;
                    return new SloStatus(
                            rs.getLong("id"),
                            rs.getString("name"),
                            slo,
                            rs.getInt("window_days"),
                            requests,
                            errors,
                            availability,
                            slo == null || availability == null ? null : remaining(errors, requests, slo),
                            slo == null || hourRequests == 0 ? null : (double) hourErrors / hourRequests / (1 - slo));
                });
    }

    /**
     * Remaining budget at regular points of the window, each computed on the requests from the start of
     * the window up to that point: the curve shows when the budget was spent.
     */
    public List<BudgetPoint> history(long serviceId, Instant now) {
        var slo = jdbc
                .query(
                        "SELECT objective, window_days FROM slos WHERE service_id = :id",
                        new MapSqlParameterSource("id", serviceId),
                        (rs, i) -> new double[] {rs.getDouble("objective"), rs.getInt("window_days")})
                .stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No SLO for this service"));
        double objective = slo[0];
        int days = (int) slo[1];
        // About 120 points: hourly up to 5 days, every 6 hours over 28 days.
        long stepHours = LongStream.of(1, 2, 3, 4, 6, 12, 24)
                .filter(h -> h * 120 >= days * 24L)
                .findFirst()
                .orElse(24);
        Instant end = now.truncatedTo(ChronoUnit.HOURS).plus(Duration.ofHours(1));
        Instant start = end.minus(Duration.ofDays(days));
        return jdbc.query(
                """
                WITH points AS (
                    SELECT generate_series(CAST(:start AS timestamptz) + make_interval(hours => CAST(:step AS INT)),
                                           CAST(:end AS timestamptz), make_interval(hours => CAST(:step AS INT))) AS time
                ),
                buckets AS (
                    SELECT p.time, COALESCE(sum(m.requests), 0) AS requests, COALESCE(sum(m.errors), 0) AS errors
                    FROM points p
                    LEFT JOIN request_minutes m ON m.service_id = :id
                         AND m.minute >= p.time - make_interval(hours => CAST(:step AS INT)) AND m.minute < p.time
                    GROUP BY p.time
                )
                SELECT time, sum(requests) OVER (ORDER BY time) AS requests, sum(errors) OVER (ORDER BY time) AS errors
                FROM buckets ORDER BY time
                """,
                new MapSqlParameterSource()
                        .addValue("id", serviceId)
                        .addValue("start", Timestamp.from(start))
                        .addValue("end", Timestamp.from(end))
                        .addValue("step", stepHours),
                (rs, i) -> {
                    long requests = rs.getLong("requests");
                    return new BudgetPoint(
                            rs.getTimestamp("time").toInstant(),
                            requests == 0 ? null : remaining(rs.getLong("errors"), requests, objective));
                });
    }

    @Transactional
    public void save(long serviceId, double objective, int windowDays) {
        jdbc.update(
                """
                INSERT INTO slos (service_id, objective, window_days, updated_at) VALUES (:id, :objective, :days, now())
                ON CONFLICT (service_id) DO UPDATE
                    SET objective = EXCLUDED.objective, window_days = EXCLUDED.window_days, updated_at = now()
                """,
                new MapSqlParameterSource()
                        .addValue("id", serviceId)
                        .addValue("objective", objective)
                        .addValue("days", windowDays));
    }

    @Transactional
    public boolean delete(long serviceId) {
        return jdbc.update("DELETE FROM slos WHERE service_id = :id", new MapSqlParameterSource("id", serviceId)) > 0;
    }

    public boolean serviceExists(long organizationId, long serviceId) {
        return !jdbc.queryForList(
                        "SELECT id FROM services WHERE id = :id AND organization_id = :organizationId",
                        new MapSqlParameterSource("id", serviceId).addValue("organizationId", organizationId),
                        Long.class)
                .isEmpty();
    }

    static double remaining(long errors, long requests, double objective) {
        return 1 - ((double) errors / requests) / (1 - objective);
    }
}
