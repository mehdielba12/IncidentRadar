package com.incidentradar.api.incident;

import com.incidentradar.api.metrics.TimeRange;
import com.incidentradar.api.topology.TopologyService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Replays an incident minute by minute on the service map: how every service behaved from a quarter
 * of an hour before the first detection until a quarter of an hour after the last one, so the spread
 * of a failure from one service to its callers can be watched.
 */
@Service
@Transactional(readOnly = true)
public class ReplayService {

    static final Duration MARGIN = Duration.ofMinutes(15);
    static final Duration MAX_LENGTH = Duration.ofHours(3);

    public record ServiceRef(long id, String name) {}

    /** One service during one minute; rates and percentiles are null without requests. */
    public record ServiceMinute(
            long serviceId, long requests, long errors, Double errorRate, Double p95Ms, long heartbeats) {}

    public record Frame(Instant time, List<ServiceMinute> services) {}

    public record ReplayIncident(
            long id,
            long serviceId,
            String title,
            String ruleType,
            String severity,
            Instant firstDetectedAt,
            Instant resolvedAt) {}

    public record ReplayDeployment(long serviceId, String version, Instant time) {}

    public record Replay(
            long incidentId,
            Instant from,
            Instant to,
            List<ServiceRef> services,
            List<TopologyService.Edge> edges,
            List<Frame> frames,
            List<ReplayIncident> incidents,
            List<ReplayDeployment> deployments) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final TopologyService topology;

    public ReplayService(NamedParameterJdbcTemplate jdbc, TopologyService topology) {
        this.jdbc = jdbc;
        this.topology = topology;
    }

    public Optional<Replay> build(long incidentId, Instant now) {
        var bounds = jdbc.query(
                "SELECT service_id, first_detected_at, last_detected_at FROM incidents WHERE id = :id",
                new MapSqlParameterSource("id", incidentId),
                (rs, i) -> new Instant[] {instant(rs, "first_detected_at"), instant(rs, "last_detected_at")});
        if (bounds.isEmpty()) {
            return Optional.empty();
        }
        Instant from = bounds.getFirst()[0].minus(MARGIN).truncatedTo(ChronoUnit.MINUTES);
        Instant to = bounds.getFirst()[1]
                .plus(MARGIN)
                .truncatedTo(ChronoUnit.MINUTES)
                .plus(Duration.ofMinutes(1));
        if (to.isAfter(now)) {
            to = now.truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofMinutes(1));
        }
        if (Duration.between(from, to).compareTo(MAX_LENGTH) > 0) {
            to = from.plus(MAX_LENGTH);
        }
        var params = new MapSqlParameterSource()
                .addValue("id", incidentId)
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to));

        // The incident's service and every service linked to it by calls during the period (directly or
        // not, in either direction): the part of the map the failure could spread through. Unrelated
        // services stay out of the replay.
        var service = jdbc.queryForMap(
                "SELECT s.id, s.organization_id FROM incidents i JOIN services s ON s.id = i.service_id WHERE i.id = :id",
                params);
        long serviceId = ((Number) service.get("id")).longValue();
        var edges = topology.edges(((Number) service.get("organization_id")).longValue(), new TimeRange(from, to));
        var ids = connected(serviceId, edges);
        params.addValue("ids", ids);
        var services = jdbc.query(
                "SELECT id, name FROM services WHERE id IN (:ids) ORDER BY name",
                params,
                (rs, i) -> new ServiceRef(rs.getLong("id"), rs.getString("name")));
        var shown = edges.stream()
                .filter(e -> ids.contains(e.callerId()) && ids.contains(e.calleeId()))
                .toList();

        // Every minute of the period, for every service, including empty minutes: a silent service shows.
        var frames = new LinkedHashMap<Instant, List<ServiceMinute>>();
        jdbc.query("""
                WITH minutes AS (
                    SELECT generate_series(CAST(:from AS timestamptz), CAST(:to AS timestamptz) - interval '1 minute',
                                           interval '1 minute') AS time
                ),
                req AS (
                    SELECT service_id, date_trunc('minute', ts) AS time, count(*) AS requests,
                           count(*) FILTER (WHERE http_status >= 500) AS errors,
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms) AS p95
                    FROM request_metrics WHERE ts >= :from AND ts < :to AND service_id IN (:ids)
                    GROUP BY 1, 2
                ),
                hb AS (
                    SELECT service_id, date_trunc('minute', ts) AS time, count(*) AS heartbeats
                    FROM heartbeats WHERE ts >= :from AND ts < :to AND service_id IN (:ids)
                    GROUP BY 1, 2
                )
                SELECT m.time, s.id AS service_id, COALESCE(req.requests, 0) AS requests,
                       COALESCE(req.errors, 0) AS errors, req.p95, COALESCE(hb.heartbeats, 0) AS heartbeats
                FROM minutes m
                CROSS JOIN (SELECT id FROM services WHERE id IN (:ids)) s
                LEFT JOIN req ON req.service_id = s.id AND req.time = m.time
                LEFT JOIN hb ON hb.service_id = s.id AND hb.time = m.time
                ORDER BY m.time, s.id
                """, params, rs -> {
            long requests = rs.getLong("requests");
            long errors = rs.getLong("errors");
            double p95 = rs.getDouble("p95");
            Double p95Ms = rs.wasNull() ? null : p95;
            frames.computeIfAbsent(instant(rs, "time"), t -> new ArrayList<>())
                    .add(new ServiceMinute(
                            rs.getLong("service_id"),
                            requests,
                            errors,
                            requests == 0 ? null : (double) errors / requests,
                            p95Ms,
                            rs.getLong("heartbeats")));
        });

        var incidents = jdbc.query(
                """
                SELECT i.id, i.service_id, i.title, r.type AS rule_type, i.severity, i.first_detected_at, i.resolved_at
                FROM incidents i JOIN alert_rules r ON r.id = i.rule_id
                WHERE i.first_detected_at >= :from AND i.first_detected_at < :to AND i.service_id IN (:ids)
                ORDER BY i.first_detected_at
                """,
                params,
                (rs, i) -> new ReplayIncident(
                        rs.getLong("id"),
                        rs.getLong("service_id"),
                        rs.getString("title"),
                        rs.getString("rule_type"),
                        rs.getString("severity"),
                        instant(rs, "first_detected_at"),
                        instant(rs, "resolved_at")));
        var deployments = jdbc.query(
                """
                SELECT service_id, version, ts FROM deployments
                WHERE ts >= :from AND ts < :to AND service_id IN (:ids) ORDER BY ts
                """,
                params,
                (rs, i) -> new ReplayDeployment(rs.getLong("service_id"), rs.getString("version"), instant(rs, "ts")));

        return Optional.of(new Replay(
                incidentId,
                from,
                to,
                services,
                shown,
                frames.entrySet().stream()
                        .map(e -> new Frame(e.getKey(), e.getValue()))
                        .toList(),
                incidents,
                deployments));
    }

    /** Services reachable from {@code start} through calls, whatever their direction. */
    static Set<Long> connected(long start, List<TopologyService.Edge> edges) {
        var found = new LinkedHashSet<Long>(List.of(start));
        var queue = new ArrayDeque<Long>(List.of(start));
        while (!queue.isEmpty()) {
            long current = queue.poll();
            for (var e : edges) {
                long other = e.callerId() == current ? e.calleeId() : e.calleeId() == current ? e.callerId() : -1;
                if (other != -1 && found.add(other)) {
                    queue.add(other);
                }
            }
        }
        return found;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
