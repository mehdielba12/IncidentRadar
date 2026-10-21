package com.incidentradar.api.logs;

import com.incidentradar.api.logs.LogDtos.LogEntry;
import com.incidentradar.api.logs.LogDtos.LogPage;
import com.incidentradar.api.metrics.TimeRange;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class LogQueryService {

    private static final String SELECT = """
            SELECT l.id, l.service_id, s.name AS service_name, l.event_id, l.ts, l.level, l.message,
                   l.request_id, l.received_at, l.exception_type, l.error_group_id
            FROM log_events l JOIN services s ON s.id = l.service_id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public LogQueryService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Criteria(
            long organizationId, Long serviceId, TimeRange range, String level, String text, String requestId) {}

    public LogPage search(Criteria criteria, int page, int size) {
        var params = new MapSqlParameterSource();
        String where = where(criteria, params, true);

        long total = jdbc.queryForObject(
                "SELECT count(*) FROM log_events l JOIN services s ON s.id = l.service_id" + where, params, Long.class);
        params.addValue("limit", size).addValue("offset", (long) page * size);
        var items = jdbc.query(
                SELECT + where + " ORDER BY l.ts DESC, l.id DESC LIMIT :limit OFFSET :offset",
                params,
                (rs, i) -> map(rs));
        return new LogPage(items, page, size, total);
    }

    /** Logs per time bucket and level, for the volume chart above the search results. */
    public record HistogramBucket(Instant time, long error, long warn, long info, long debug, long trace) {}

    public record Histogram(long bucketSeconds, List<HistogramBucket> buckets) {}

    /**
     * Every bucket of the period, empty ones included, with the search's filters except the level: the chart shows
     * how the levels split, the list below shows the chosen one.
     */
    public Histogram histogram(Criteria criteria) {
        var params = new MapSqlParameterSource();
        String where = where(criteria, params, false);
        long bucket = criteria.range().bucket().toSeconds();
        params.addValue("bucket", bucket);
        var buckets = jdbc.query(
                """
                WITH buckets AS (
                    SELECT generate_series(
                               date_bin(make_interval(secs => :bucket), CAST(:from AS timestamptz), TIMESTAMPTZ '2000-01-01'),
                               CAST(:to AS timestamptz) - interval '1 microsecond',
                               make_interval(secs => :bucket)) AS time
                ),
                counts AS (
                    SELECT date_bin(make_interval(secs => :bucket), l.ts, TIMESTAMPTZ '2000-01-01') AS time,
                           count(*) FILTER (WHERE l.level = 'ERROR') AS error,
                           count(*) FILTER (WHERE l.level = 'WARN') AS warn,
                           count(*) FILTER (WHERE l.level = 'INFO') AS info,
                           count(*) FILTER (WHERE l.level = 'DEBUG') AS debug,
                           count(*) FILTER (WHERE l.level = 'TRACE') AS trace
                    FROM log_events l JOIN services s ON s.id = l.service_id
                """ + where + """
                    GROUP BY 1
                )
                SELECT b.time, COALESCE(c.error, 0) AS error, COALESCE(c.warn, 0) AS warn, COALESCE(c.info, 0) AS info,
                       COALESCE(c.debug, 0) AS debug, COALESCE(c.trace, 0) AS trace
                FROM buckets b LEFT JOIN counts c ON c.time = b.time
                ORDER BY b.time
                """,
                params,
                (rs, i) -> new HistogramBucket(
                        rs.getTimestamp("time").toInstant(),
                        rs.getLong("error"),
                        rs.getLong("warn"),
                        rs.getLong("info"),
                        rs.getLong("debug"),
                        rs.getLong("trace")));
        return new Histogram(bucket, buckets);
    }

    private static String where(Criteria criteria, MapSqlParameterSource params, boolean withLevel) {
        params.addValue("from", Timestamp.from(criteria.range().from()))
                .addValue("to", Timestamp.from(criteria.range().to()))
                .addValue("organizationId", criteria.organizationId());
        var where = new StringBuilder(" WHERE l.ts >= :from AND l.ts < :to AND s.organization_id = :organizationId");
        if (criteria.serviceId() != null) {
            where.append(" AND l.service_id = :serviceId");
            params.addValue("serviceId", criteria.serviceId());
        }
        if (withLevel && criteria.level() != null) {
            where.append(" AND l.level = :level");
            params.addValue("level", criteria.level().toUpperCase(Locale.ROOT));
        }
        if (criteria.requestId() != null) {
            where.append(" AND l.request_id = :requestId");
            params.addValue("requestId", criteria.requestId());
        }
        if (criteria.text() != null) {
            // The search text is a bind parameter; LIKE wildcards it contains are escaped.
            where.append(" AND l.message ILIKE :text ESCAPE '\\'");
            params.addValue("text", "%" + escapeLike(criteria.text()) + "%");
        }
        return where.toString();
    }

    public Optional<LogEntry> find(long organizationId, long id) {
        return jdbc
                .query(
                        SELECT + " WHERE l.id = :id AND s.organization_id = :organizationId",
                        new MapSqlParameterSource("id", id).addValue("organizationId", organizationId),
                        (rs, i) -> map(rs))
                .stream()
                .findFirst();
    }

    static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static LogEntry map(ResultSet rs) throws SQLException {
        return new LogEntry(
                rs.getLong("id"),
                rs.getLong("service_id"),
                rs.getString("service_name"),
                rs.getObject("event_id", UUID.class),
                rs.getTimestamp("ts").toInstant(),
                rs.getString("level"),
                rs.getString("message"),
                rs.getString("request_id"),
                rs.getTimestamp("received_at").toInstant(),
                rs.getString("exception_type"),
                (Long) rs.getObject("error_group_id"));
    }
}
