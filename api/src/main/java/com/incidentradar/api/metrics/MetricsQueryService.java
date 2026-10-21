package com.incidentradar.api.metrics;

import com.incidentradar.api.metrics.MetricsDtos.Bucket;
import com.incidentradar.api.metrics.MetricsDtos.DeploymentResponse;
import com.incidentradar.api.metrics.MetricsDtos.Overview;
import com.incidentradar.api.metrics.MetricsDtos.ServiceOverview;
import com.incidentradar.api.metrics.MetricsDtos.TimeSeries;
import com.incidentradar.common.metrics.LatencyHistogram;
import com.incidentradar.common.service.Environment;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Dashboard aggregations, computed in PostgreSQL. */
@Service
@Transactional(readOnly = true)
public class MetricsQueryService {

    /**
     * Beyond this, metrics come from the per-minute rollups (plus the raw requests of the minutes not rolled
     * up yet): p95 is then read from summed latency histograms, accurate to the width of a bucket. Shorter
     * periods are computed exactly from raw requests.
     */
    static final Duration ROLLUP_ABOVE = Duration.ofHours(3);

    private final NamedParameterJdbcTemplate jdbc;
    private final RollupWatermark watermark;

    public MetricsQueryService(NamedParameterJdbcTemplate jdbc, RollupWatermark watermark) {
        this.jdbc = jdbc;
        this.watermark = watermark;
    }

    public Overview overview(long organizationId, TimeRange range, Environment environment) {
        String sql = """
                SELECT s.id, s.name, s.environment, s.active,
                       COALESCE(m.requests, 0) AS requests,
                       COALESCE(m.errors, 0)   AS errors,
                       m.p95,
                       (SELECT max(h.ts) FROM heartbeats h WHERE h.service_id = s.id) AS last_heartbeat,
                       (SELECT count(*) FROM incidents i
                        WHERE i.service_id = s.id AND i.status <> 'RESOLVED') AS open_incidents
                FROM services s
                LEFT JOIN (
                    SELECT service_id,
                           count(*)                                           AS requests,
                           count(*) FILTER (WHERE http_status >= 500)         AS errors,
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms) AS p95
                    FROM request_metrics
                    WHERE ts >= :from AND ts < :to
                      AND service_id IN (SELECT id FROM services WHERE organization_id = :organizationId)
                    GROUP BY service_id
                ) m ON m.service_id = s.id
                WHERE s.organization_id = :organizationId
                  AND (CAST(:environment AS VARCHAR) IS NULL OR s.environment = :environment)
                ORDER BY s.name
                """;
        var params = rangeParams(range)
                .addValue("environment", environment == null ? null : environment.name())
                .addValue("organizationId", organizationId);
        if (range.duration().compareTo(ROLLUP_ABOVE) > 0) {
            return rolledOverview(range, params);
        }
        var services = jdbc.query(sql, params, (rs, i) -> {
            long requests = rs.getLong("requests");
            long errors = rs.getLong("errors");
            return new ServiceOverview(
                    rs.getLong("id"),
                    rs.getString("name"),
                    Environment.valueOf(rs.getString("environment")),
                    rs.getBoolean("active"),
                    requests,
                    errors,
                    requests == 0 ? null : (double) errors / requests,
                    nullableDouble(rs, "p95"),
                    instant(rs, "last_heartbeat"),
                    rs.getLong("open_incidents"));
        });
        return new Overview(range.from(), range.to(), services);
    }

    /** The service must belong to the caller's organization: check with {@link #serviceInOrganization}. */
    public TimeSeries timeSeries(long serviceId, TimeRange range) {
        long bucketSeconds = range.bucket().toSeconds();
        if (range.duration().compareTo(ROLLUP_ABOVE) > 0) {
            return rolledTimeSeries(serviceId, range, bucketSeconds);
        }
        // Every bucket of the period is returned, including empty ones, so charts show gaps honestly.
        String sql = """
                WITH buckets AS (
                    SELECT generate_series(
                               date_bin(make_interval(secs => :bucket), CAST(:from AS timestamptz), TIMESTAMPTZ '2000-01-01'),
                               CAST(:to AS timestamptz) - interval '1 microsecond',
                               make_interval(secs => :bucket)) AS time
                ),
                metrics AS (
                    SELECT date_bin(make_interval(secs => :bucket), ts, TIMESTAMPTZ '2000-01-01') AS time,
                           count(*)                                   AS requests,
                           count(*) FILTER (WHERE http_status >= 500) AS errors,
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms) AS p95
                    FROM request_metrics
                    WHERE service_id = :serviceId AND ts >= :from AND ts < :to
                    GROUP BY 1
                )
                SELECT b.time, COALESCE(m.requests, 0) AS requests, COALESCE(m.errors, 0) AS errors, m.p95
                FROM buckets b LEFT JOIN metrics m ON m.time = b.time
                ORDER BY b.time
                """;
        var params = rangeParams(range).addValue("serviceId", serviceId).addValue("bucket", bucketSeconds);
        var buckets = jdbc.query(sql, params, (rs, i) -> {
            long requests = rs.getLong("requests");
            long errors = rs.getLong("errors");
            return new Bucket(
                    instant(rs, "time"),
                    requests,
                    errors,
                    requests == 0 ? null : (double) errors / requests,
                    nullableDouble(rs, "p95"));
        });
        return new TimeSeries(serviceId, range.from(), range.to(), bucketSeconds, buckets);
    }

    /**
     * Rollups for the whole minutes before the watermark, raw requests after it, in one shape: per service
     * and minute, requests, errors and latency histogram. {@code :serviceId} null for every service.
     */
    private static String source() {
        return """
                SELECT service_id, minute, requests, errors, latency_buckets FROM request_minutes
                WHERE minute >= :rolledFrom AND minute < :rolledTo
                  AND (CAST(:serviceId AS BIGINT) IS NULL OR service_id = :serviceId)
                  AND service_id IN (SELECT id FROM services WHERE organization_id = :organizationId)
                UNION ALL
                SELECT service_id, date_trunc('minute', ts), count(*), count(*) FILTER (WHERE http_status >= 500), %s
                FROM request_metrics
                WHERE ts >= :rawFrom AND ts < :to
                  AND (CAST(:serviceId AS BIGINT) IS NULL OR service_id = :serviceId)
                  AND service_id IN (SELECT id FROM services WHERE organization_id = :organizationId)
                GROUP BY 1, 2
                """.formatted(LatencyHistogram.sqlArray("duration_ms"));
    }

    private MapSqlParameterSource rolledParams(TimeRange range, Long serviceId, MapSqlParameterSource params) {
        Instant from = range.from().truncatedTo(ChronoUnit.MINUTES);
        Instant rolledUntil = watermark.rolledUntil();
        Instant split = rolledUntil == null || rolledUntil.isBefore(from)
                ? from
                : rolledUntil.isAfter(range.to()) ? range.to() : rolledUntil;
        return params.addValue("rolledFrom", Timestamp.from(from))
                .addValue("rolledTo", Timestamp.from(split))
                .addValue("rawFrom", Timestamp.from(split))
                .addValue("serviceId", serviceId);
    }

    private Overview rolledOverview(TimeRange range, MapSqlParameterSource params) {
        String sql = """
                WITH src AS (%s),
                totals AS (
                    SELECT service_id, sum(requests) AS requests, sum(errors) AS errors FROM src GROUP BY service_id
                ),
                histograms AS (
                    SELECT service_id, array_agg(n ORDER BY i) AS buckets
                    FROM (SELECT service_id, i, sum(v) AS n
                          FROM src, unnest(latency_buckets) WITH ORDINALITY AS u(v, i) GROUP BY service_id, i) h
                    GROUP BY service_id
                )
                SELECT s.id, s.name, s.environment, s.active,
                       COALESCE(t.requests, 0) AS requests, COALESCE(t.errors, 0) AS errors, h.buckets,
                       (SELECT max(hb.ts) FROM heartbeats hb WHERE hb.service_id = s.id) AS last_heartbeat,
                       (SELECT count(*) FROM incidents i
                        WHERE i.service_id = s.id AND i.status <> 'RESOLVED') AS open_incidents
                FROM services s
                LEFT JOIN totals t ON t.service_id = s.id
                LEFT JOIN histograms h ON h.service_id = s.id
                WHERE s.organization_id = :organizationId
                  AND (CAST(:environment AS VARCHAR) IS NULL OR s.environment = :environment)
                ORDER BY s.name
                """.formatted(source());
        var services = jdbc.query(sql, rolledParams(range, null, params), (rs, i) -> {
            long requests = rs.getLong("requests");
            long errors = rs.getLong("errors");
            return new ServiceOverview(
                    rs.getLong("id"),
                    rs.getString("name"),
                    Environment.valueOf(rs.getString("environment")),
                    rs.getBoolean("active"),
                    requests,
                    errors,
                    requests == 0 ? null : (double) errors / requests,
                    p95(rs.getArray("buckets")),
                    instant(rs, "last_heartbeat"),
                    rs.getLong("open_incidents"));
        });
        return new Overview(range.from(), range.to(), services);
    }

    private TimeSeries rolledTimeSeries(long serviceId, TimeRange range, long bucketSeconds) {
        String sql = """
                WITH src AS (%s),
                binned AS (
                    SELECT date_bin(make_interval(secs => :bucket), minute, TIMESTAMPTZ '2000-01-01') AS time,
                           requests, errors, latency_buckets
                    FROM src
                ),
                totals AS (SELECT time, sum(requests) AS requests, sum(errors) AS errors FROM binned GROUP BY time),
                histograms AS (
                    SELECT time, array_agg(n ORDER BY i) AS buckets
                    FROM (SELECT time, i, sum(v) AS n
                          FROM binned, unnest(latency_buckets) WITH ORDINALITY AS u(v, i) GROUP BY time, i) h
                    GROUP BY time
                ),
                buckets AS (
                    SELECT generate_series(
                               date_bin(make_interval(secs => :bucket), CAST(:from AS timestamptz), TIMESTAMPTZ '2000-01-01'),
                               CAST(:to AS timestamptz) - interval '1 microsecond',
                               make_interval(secs => :bucket)) AS time
                )
                SELECT b.time, COALESCE(t.requests, 0) AS requests, COALESCE(t.errors, 0) AS errors, h.buckets
                FROM buckets b LEFT JOIN totals t ON t.time = b.time LEFT JOIN histograms h ON h.time = b.time
                ORDER BY b.time
                """.formatted(source());
        var params = rolledParams(range, serviceId, rangeParams(range))
                .addValue("bucket", bucketSeconds)
                .addValue("organizationId", organizationOf(serviceId));
        var buckets = jdbc.query(sql, params, (rs, i) -> {
            long requests = rs.getLong("requests");
            long errors = rs.getLong("errors");
            return new Bucket(
                    instant(rs, "time"),
                    requests,
                    errors,
                    requests == 0 ? null : (double) errors / requests,
                    p95(rs.getArray("buckets")));
        });
        return new TimeSeries(serviceId, range.from(), range.to(), bucketSeconds, buckets);
    }

    private static Double p95(Array buckets) throws SQLException {
        if (buckets == null) {
            return null;
        }
        var counts = new long[LatencyHistogram.SIZE];
        Object[] values = (Object[]) buckets.getArray();
        for (int i = 0; i < Math.min(values.length, counts.length); i++) {
            counts[i] = values[i] == null ? 0 : ((Number) values[i]).longValue();
        }
        return LatencyHistogram.percentile(counts, 0.95);
    }

    /**
     * The organization's active services over the period, as short series for the dashboard cards: requests and
     * error rate per bucket (null without requests).
     */
    public record Sparkline(long serviceId, List<Long> requests, List<Double> errorRates) {}

    public List<Sparkline> sparklines(long organizationId, TimeRange range) {
        var ids = jdbc.queryForList(
                "SELECT id FROM services WHERE organization_id = :organizationId AND active ORDER BY name",
                new MapSqlParameterSource("organizationId", organizationId),
                Long.class);
        return ids.stream()
                .map(id -> {
                    var buckets = timeSeries(id, range).buckets();
                    return new Sparkline(
                            id,
                            buckets.stream().map(Bucket::requests).toList(),
                            buckets.stream().map(Bucket::errorRate).toList());
                })
                .toList();
    }

    public boolean serviceInOrganization(long organizationId, long serviceId) {
        return !jdbc.queryForList(
                        "SELECT id FROM services WHERE id = :id AND organization_id = :organizationId",
                        new MapSqlParameterSource("id", serviceId).addValue("organizationId", organizationId),
                        Long.class)
                .isEmpty();
    }

    private long organizationOf(long serviceId) {
        return jdbc.queryForObject(
                "SELECT organization_id FROM services WHERE id = :id",
                new MapSqlParameterSource("id", serviceId),
                Long.class);
    }

    public List<DeploymentResponse> deployments(long organizationId, Long serviceId, TimeRange range) {
        String sql = """
                SELECT d.id, d.service_id, s.name, d.ts, d.version, d.description
                FROM deployments d JOIN services s ON s.id = d.service_id
                WHERE d.ts >= :from AND d.ts < :to AND s.organization_id = :organizationId
                  AND (CAST(:serviceId AS BIGINT) IS NULL OR d.service_id = :serviceId)
                ORDER BY d.ts DESC
                LIMIT 200
                """;
        var params = rangeParams(range).addValue("serviceId", serviceId).addValue("organizationId", organizationId);
        return jdbc.query(
                sql,
                params,
                (rs, i) -> new DeploymentResponse(
                        rs.getLong("id"),
                        rs.getLong("service_id"),
                        rs.getString("name"),
                        instant(rs, "ts"),
                        rs.getString("version"),
                        rs.getString("description")));
    }

    static MapSqlParameterSource rangeParams(TimeRange range) {
        return new MapSqlParameterSource()
                .addValue("from", Timestamp.from(range.from()))
                .addValue("to", Timestamp.from(range.to()));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }
}
