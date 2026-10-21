package com.incidentradar.api.errors;

import com.incidentradar.api.support.Sql;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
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
 * Error groups, built by the worker from ERROR logs: the list to triage, one group with its stack trace and
 * occurrences, and its status (to fix, fixed, ignored).
 */
@Service
public class ErrorService {

    /** Hourly occurrences over the last 24 hours, for the list's small bars. */
    static final int HOURS = 24;

    public record ErrorGroup(
            long id,
            long serviceId,
            String serviceName,
            String title,
            String exceptionType,
            String culprit,
            String status,
            long occurrences,
            Instant firstSeen,
            Instant lastSeen,
            String firstVersion,
            String lastVersion,
            Instant regressedAt,
            Instant resolvedAt,
            /** occurrences per hour, oldest first, last 24 hours (logs are kept 7 days) */
            List<Integer> lastDay) {}

    public record Occurrence(long logId, Instant time, String message, String requestId) {}

    public record Detail(
            ErrorGroup group,
            String sampleMessage,
            String stackTrace,
            List<Bucket> perHour,
            List<Occurrence> occurrences,
            long occurrences24h,
            long occurrences7d) {}

    public record Bucket(Instant time, int count) {}

    private final NamedParameterJdbcTemplate jdbc;

    public ErrorService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param serviceId null for every service
     * @param status UNRESOLVED, RESOLVED, IGNORED or ALL
     * @param sort recent (last seen), frequent (occurrences in 24 h) or new (first seen)
     * @param q text searched in the title and the culprit, or null
     */
    @Transactional(readOnly = true)
    public List<ErrorGroup> list(long organizationId, Long serviceId, String status, String sort, String q, int limit) {
        var params = new MapSqlParameterSource("org", organizationId)
                .addValue("service", serviceId)
                .addValue("status", status)
                .addValue("q", q == null || q.isBlank() ? null : Sql.contains(q.strip()))
                .addValue("limit", limit);
        String order = switch (sort) {
            case "frequent" -> "recent_count DESC, g.last_seen DESC";
            case "new" -> "g.first_seen DESC";
            default -> "g.last_seen DESC";
        };
        var groups = jdbc.query(SELECT + """
                 WHERE s.organization_id = :org
                   AND (CAST(:service AS BIGINT) IS NULL OR g.service_id = :service)
                   AND (CAST(:status AS TEXT) = 'ALL' OR g.status = :status)
                   AND (CAST(:q AS TEXT) IS NULL OR g.title ILIKE :q ESCAPE '\\' OR g.culprit ILIKE :q ESCAPE '\\')
                 ORDER BY
                """ + order + " LIMIT :limit", params, (rs, n) -> map(rs, List.of()));
        return withLastDay(groups);
    }

    @Transactional(readOnly = true)
    public Detail get(long organizationId, long id) {
        var params = new MapSqlParameterSource("id", id).addValue("org", organizationId);
        var rows = jdbc.query(
                SELECT + " WHERE g.id = :id AND s.organization_id = :org",
                params,
                (rs, n) -> Map.entry(
                        map(rs, List.of()),
                        new String[] {rs.getString("sample_message"), rs.getString("stack_trace")}));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Error not found");
        }
        var group = withLastDay(List.of(rows.getFirst().getKey())).getFirst();
        var perHour = jdbc.query(
                """
                SELECT h.time, COALESCE(c.count, 0) AS count
                FROM generate_series(date_trunc('hour', now()) - interval '7 days', date_trunc('hour', now()), interval '1 hour') AS h(time)
                LEFT JOIN (SELECT date_trunc('hour', ts) AS time, count(*) AS count FROM log_events
                           WHERE error_group_id = :id AND ts > now() - interval '7 days 1 hour' GROUP BY 1) c ON c.time = h.time
                ORDER BY h.time
                """, params, (rs, n) -> new Bucket(rs.getTimestamp("time").toInstant(), rs.getInt("count")));
        var occurrences = jdbc.query(
                """
                SELECT id, ts, message, request_id FROM log_events WHERE error_group_id = :id
                ORDER BY ts DESC LIMIT 20
                """,
                params,
                (rs, n) -> new Occurrence(
                        rs.getLong("id"),
                        rs.getTimestamp("ts").toInstant(),
                        rs.getString("message"),
                        rs.getString("request_id")));
        long day = perHour.stream()
                .filter(b -> b.time().isAfter(Instant.now().minusSeconds(24 * 3600)))
                .mapToLong(Bucket::count)
                .sum();
        long week = perHour.stream().mapToLong(Bucket::count).sum();
        String[] texts = rows.getFirst().getValue();
        return new Detail(group, texts[0], texts[1], perHour, occurrences, day, week);
    }

    /** UNRESOLVED, RESOLVED or IGNORED. */
    @Transactional
    public Detail setStatus(long organizationId, long id, String status) {
        int updated = jdbc.update(
                """
                UPDATE error_groups g SET status = :status,
                       resolved_at = CASE WHEN CAST(:status AS TEXT) = 'RESOLVED' THEN now() ELSE NULL END,
                       regressed_at = CASE WHEN CAST(:status AS TEXT) = 'UNRESOLVED' THEN g.regressed_at ELSE NULL END
                FROM services s
                WHERE g.id = :id AND s.id = g.service_id AND s.organization_id = :org
                """,
                new MapSqlParameterSource("id", id)
                        .addValue("org", organizationId)
                        .addValue("status", status));
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Error not found");
        }
        return get(organizationId, id);
    }

    private static final String SELECT = """
            SELECT g.*, s.name AS service_name,
                   (SELECT count(*) FROM log_events l WHERE l.error_group_id = g.id AND l.ts > now() - interval '1 day') AS recent_count
            FROM error_groups g JOIN services s ON s.id = g.service_id
            """;

    /** Adds the hourly occurrences of the last 24 hours to each group, in one query. */
    private List<ErrorGroup> withLastDay(List<ErrorGroup> groups) {
        if (groups.isEmpty()) {
            return groups;
        }
        Map<Long, int[]> counts = new HashMap<>();
        Instant start =
                Instant.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS).minusSeconds((HOURS - 1) * 3600L);
        jdbc.query(
                """
                SELECT error_group_id, date_trunc('hour', ts) AS hour, count(*) AS count FROM log_events
                WHERE error_group_id IN (:ids) AND ts >= :start GROUP BY 1, 2
                """,
                new MapSqlParameterSource(
                                "ids", groups.stream().map(ErrorGroup::id).toList())
                        .addValue("start", Timestamp.from(start)),
                rs -> {
                    int hour = (int)
                            ((rs.getTimestamp("hour").toInstant().getEpochSecond() - start.getEpochSecond()) / 3600);
                    if (hour >= 0 && hour < HOURS) {
                        counts.computeIfAbsent(rs.getLong("error_group_id"), k -> new int[HOURS])[hour] =
                                rs.getInt("count");
                    }
                });
        var out = new ArrayList<ErrorGroup>(groups.size());
        for (var g : groups) {
            int[] c = counts.getOrDefault(g.id(), new int[HOURS]);
            var lastDay = new ArrayList<Integer>(HOURS);
            for (int v : c) {
                lastDay.add(v);
            }
            out.add(new ErrorGroup(
                    g.id(),
                    g.serviceId(),
                    g.serviceName(),
                    g.title(),
                    g.exceptionType(),
                    g.culprit(),
                    g.status(),
                    g.occurrences(),
                    g.firstSeen(),
                    g.lastSeen(),
                    g.firstVersion(),
                    g.lastVersion(),
                    g.regressedAt(),
                    g.resolvedAt(),
                    lastDay));
        }
        return out;
    }

    private static ErrorGroup map(ResultSet rs, List<Integer> lastDay) throws SQLException {
        return new ErrorGroup(
                rs.getLong("id"),
                rs.getLong("service_id"),
                rs.getString("service_name"),
                rs.getString("title"),
                rs.getString("exception_type"),
                rs.getString("culprit"),
                rs.getString("status"),
                rs.getLong("occurrences"),
                rs.getTimestamp("first_seen").toInstant(),
                rs.getTimestamp("last_seen").toInstant(),
                rs.getString("first_version"),
                rs.getString("last_version"),
                instant(rs, "regressed_at"),
                instant(rs, "resolved_at"),
                lastDay);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
