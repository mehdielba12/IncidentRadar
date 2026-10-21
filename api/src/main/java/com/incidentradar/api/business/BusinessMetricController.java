package com.incidentradar.api.business;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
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
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Business metrics sent by the applications ({@code metric} events): the list with their last hour against the same
 * hour the day before, one metric over 24 hours or 7 days with the previous period drawn behind, and how a metric is
 * named and aggregated.
 */
@RestController
@RequestMapping("/api/business-metrics")
@Validated
public class BusinessMetricController {

    /** Points of the small strips of the list (last 24 hours, 30-minute buckets). */
    static final int STRIP = 48;

    public record Definition(
            @Size(max = 100) String label,
            @Size(max = 20) String unit,
            @NotNull @Pattern(regexp = "SUM|AVG") String aggregation) {}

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

    public BusinessMetricController(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Metrics seen in the last 7 days. */
    @GetMapping
    @Transactional(readOnly = true)
    public List<Metric> list(@AuthenticationPrincipal AuthenticatedUser user) {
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
                new MapSqlParameterSource("org", user.organizationId())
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

    @GetMapping("/{serviceId}/{name}")
    @Transactional(readOnly = true)
    public Series series(
            @PathVariable long serviceId,
            @PathVariable String name,
            @RequestParam(defaultValue = "24") @Min(1) @Max(168) int hours,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var metric = list(user).stream()
                .filter(m -> m.serviceId() == serviceId && m.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Metric not found"));
        int bucket = hours <= 6 ? 5 : hours <= 24 ? 15 : 60;
        int offset = hours <= 24 ? 24 : 168;
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        var points = buckets(metric, now.minus(Duration.ofHours(hours)), now, bucket, offset);
        return new Series(metric, hours, bucket, offset, points);
    }

    @PutMapping("/{serviceId}/{name}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Definition define(
            @PathVariable long serviceId,
            @PathVariable String name,
            @Valid @RequestBody Definition definition,
            @AuthenticationPrincipal AuthenticatedUser user) {
        boolean ours = !jdbc.queryForList(
                        "SELECT id FROM services WHERE id = :id AND organization_id = :org",
                        new MapSqlParameterSource("id", serviceId).addValue("org", user.organizationId()),
                        Long.class)
                .isEmpty();
        if (!ours || !name.matches("^[a-z][a-z0-9_.]{0,63}$")) {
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
                        .addValue(
                                "label",
                                definition.label() == null
                                        ? ""
                                        : definition.label().strip())
                        .addValue(
                                "unit",
                                definition.unit() == null
                                        ? ""
                                        : definition.unit().strip())
                        .addValue("aggregation", definition.aggregation()));
        return definition;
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
