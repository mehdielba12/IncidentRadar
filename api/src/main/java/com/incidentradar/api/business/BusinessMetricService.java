package com.incidentradar.api.business;

import com.incidentradar.api.service.MonitoredServiceService;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Business metrics sent by the applications ({@code metric} events): their last hour against the same hour the day
 * before, one metric over a period with the period before, and how each is named and aggregated.
 */
@Service
public class BusinessMetricService {

    /** Points of the small strips of the list (last 24 hours, 30-minute buckets). */
    static final int STRIP = 48;

    /**
     * @param lastHour        sum (or average) of the last hour
     * @param sameHourBefore  same hour the day before
     * @param strip           last 24 hours in 30-minute buckets, oldest first (null where there was no point for an
     *                        average)
     */
    public record Metric(
            long serviceId,
            String serviceName,
            String name,
            String label,
            String unit,
            String aggregation,
            Double lastHour,
            Double sameHourBefore,
            Instant lastSeen,
            List<Double> strip) {}

    public record Point(Instant time, Double value, Double previous) {}

    /**
     * @param previousOffsetHours the previous series is the same metric this many hours earlier (24 or 168)
     */
    public record Series(Metric metric, int hours, int bucketMinutes, int previousOffsetHours, List<Point> points) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final MonitoredServiceService services;

    public BusinessMetricService(NamedParameterJdbcTemplate jdbc, MonitoredServiceService services) {
        this.jdbc = jdbc;
        this.services = services;
    }

    /** Metrics seen in the last 7 days. */
    @Transactional(readOnly = true)
    public List<Metric> list(long organizationId) {
        Instant now = Instant.now();
        var metrics = jdbc.query(
                """
                SELECT p.service_id, s.name AS service_name, p.name, COALESCE(d.label, '') AS label, COALESCE(d.unit, '') AS unit,
                       COALESCE(d.aggregation, 'SUM') AS aggregation, max(p.ts) AS last_seen
                FROM metric_points p JOIN services s ON s.id = p.service_id
                LEFT JOIN metric_definitions d ON d.service_id = p.service_id AND d.name = p.name
                WHERE s.organization_id = :org AND p.ts > :weekAgo
                GROUP BY p.service_id, s.name, p.name, d.label, d.unit, d.aggregation
                ORDER BY s.name, p.name
                """,
                new MapSqlParameterSource("org", organizationId)
                        .addValue("weekAgo", Timestamp.from(now.minus(Duration.ofDays(7)))),
                (rs, n) -> new Metric(
                        rs.getLong("service_id"),
                        rs.getString("service_name"),
                        rs.getString("name"),
                        rs.getString("label"),
                        rs.getString("unit"),
                        rs.getString("aggregation"),
                        null,
                        null,
                        rs.getTimestamp("last_seen").toInstant(),
                        List.of()));
        var out = new ArrayList<Metric>(metrics.size());
        for (var m : metrics) {
            var strip = buckets(
                            m,
                            Instant.ofEpochSecond(now.getEpochSecond() / 1800 * 1800 - (STRIP - 1) * 1800L),
                            now,
                            30,
                            0)
                    .stream()
                    .map(Point::value)
                    .toList();
            Double lastHour = value(m, now.minus(Duration.ofHours(1)), now);
            Double before = value(m, now.minus(Duration.ofHours(25)), now.minus(Duration.ofHours(24)));
            out.add(new Metric(
                    m.serviceId(),
                    m.serviceName(),
                    m.name(),
                    m.label(),
                    m.unit(),
                    m.aggregation(),
                    lastHour,
                    before,
                    m.lastSeen(),
                    strip));
        }
        return out;
    }

    /** One metric over the last {@code hours}, with the same period a day (or a week) earlier. */
    @Transactional(readOnly = true)
    public Series series(long organizationId, long serviceId, String name, int hours) {
        var metric = list(organizationId).stream()
                .filter(m -> m.serviceId() == serviceId && m.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Metric not found"));
        int bucket = hours <= 6 ? 5 : hours <= 24 ? 15 : 60;
        int offset = hours <= 24 ? 24 : 168;
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        var points = buckets(metric, now.minus(Duration.ofHours(hours)), now, bucket, offset);
        return new Series(metric, hours, bucket, offset, points);
    }

    /** How a metric is shown: its label and unit, and whether its values add up (SUM) or are averaged (AVG). */
    @Transactional
    public void define(
            long organizationId, long serviceId, String name, String label, String unit, String aggregation) {
        services.requireService(organizationId, serviceId);
        if (!name.matches("^[a-z][a-z0-9_.]{0,63}$")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Metric not found");
        }
        jdbc.update(
                """
                INSERT INTO metric_definitions (service_id, name, label, unit, aggregation)
                VALUES (:service, :name, :label, :unit, :aggregation)
                ON CONFLICT (service_id, name) DO UPDATE SET label = EXCLUDED.label, unit = EXCLUDED.unit,
                                                             aggregation = EXCLUDED.aggregation
                """,
                new MapSqlParameterSource("service", serviceId)
                        .addValue("name", name)
                        .addValue("label", label == null ? "" : label.strip())
                        .addValue("unit", unit == null ? "" : unit.strip())
                        .addValue("aggregation", aggregation));
    }

    /** The metric over [from, to): sum, or average for gauges; null for an average without points. */
    private Double value(Metric m, Instant from, Instant to) {
        String expression = "AVG".equals(m.aggregation()) ? "avg(value)" : "COALESCE(sum(value), 0)";
        return jdbc.queryForObject(
                "SELECT " + expression
                        + " FROM metric_points WHERE service_id = :service AND name = :name AND ts >= :from AND ts < :to",
                new MapSqlParameterSource("service", m.serviceId())
                        .addValue("name", m.name())
                        .addValue("from", Timestamp.from(from))
                        .addValue("to", Timestamp.from(to)),
                Double.class);
    }

    /**
     * Every bucket of [from, to), empty ones included; with {@code offsetHours > 0}, the value of the same bucket that
     * many hours earlier too.
     */
    private List<Point> buckets(Metric m, Instant from, Instant to, int bucketMinutes, int offsetHours) {
        long bucket = bucketMinutes * 60L;
        long start = from.getEpochSecond() / bucket * bucket;
        String expression = "AVG".equals(m.aggregation()) ? "avg(value)" : "sum(value)";
        var params = new MapSqlParameterSource("service", m.serviceId())
                .addValue("name", m.name())
                .addValue("bucket", bucket)
                .addValue("from", Timestamp.from(Instant.ofEpochSecond(start).minus(Duration.ofHours(offsetHours))))
                .addValue("to", Timestamp.from(to));
        Map<Long, Double> values = new HashMap<>();
        jdbc.query(
                "SELECT floor(extract(epoch FROM ts) / :bucket) * :bucket AS b, " + expression + " AS v"
                        + " FROM metric_points WHERE service_id = :service AND name = :name AND ts >= :from AND ts < :to"
                        + " GROUP BY 1",
                params,
                rs -> {
                    values.put(rs.getLong("b"), rs.getDouble("v"));
                });
        boolean sum = !"AVG".equals(m.aggregation());
        var points = new ArrayList<Point>();
        for (long b = start; b < to.getEpochSecond(); b += bucket) {
            Double v = values.getOrDefault(b, sum ? 0.0 : null);
            Double previous = offsetHours == 0 ? null : values.getOrDefault(b - offsetHours * 3600L, sum ? 0.0 : null);
            points.add(new Point(Instant.ofEpochSecond(b), v, previous));
        }
        return points;
    }
}
