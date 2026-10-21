package com.incidentradar.api.incident;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Groups incidents across services.
 *
 * <p>Two incidents are related when they started within {@link #WINDOW} of each other and either
 * concern the same service, or their services logged errors for the same requests: the request id
 * propagated between services shows that a failing call went through both. For those shared
 * requests, the service that logged its error first is the probable origin (the called service
 * fails, then its caller reports the failure). This is a hint for the investigation, not a proof.
 */
@Service
@Transactional(readOnly = true)
public class CorrelationService {

    static final Duration WINDOW = Duration.ofMinutes(5);
    static final int MIN_SHARED_REQUESTS = 3;

    /**
     * @param sharedRequests        failing requests seen in both services' error logs
     * @param probableOrigin        true when the related incident is probably the cause of this one
     * @param probableConsequence   true when this incident is probably the cause of the related one
     */
    public record RelatedIncident(
            long id,
            String title,
            String ruleType,
            String status,
            long serviceId,
            String serviceName,
            Instant firstDetectedAt,
            boolean sameService,
            long sharedRequests,
            boolean probableOrigin,
            boolean probableConsequence) {}

    /** Related incidents shown together; {@code originId} is the probable cause when one stands out. */
    public record Group(List<Long> incidentIds, Long originId) {}

    private final NamedParameterJdbcTemplate jdbc;

    public CorrelationService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Groups the given incidents (union of their relations); single incidents are left out. */
    public List<Group> groups(List<Long> incidentIds) {
        var parent = new HashMap<Long, Long>();
        incidentIds.forEach(id -> parent.put(id, id));
        var originVotes = new HashMap<Long, Integer>();
        for (long id : incidentIds) {
            for (var related : related(id)) {
                if (!parent.containsKey(related.id())) {
                    continue; // only group incidents of the list
                }
                union(parent, id, related.id());
                if (related.probableOrigin()) {
                    originVotes.merge(related.id(), 1, Integer::sum);
                }
            }
        }
        var byRoot = new LinkedHashMap<Long, List<Long>>();
        for (long id : incidentIds) {
            byRoot.computeIfAbsent(find(parent, id), k -> new ArrayList<>()).add(id);
        }
        return byRoot.values().stream()
                .filter(members -> members.size() > 1)
                .map(members -> new Group(
                        members,
                        members.stream()
                                .filter(originVotes::containsKey)
                                .max(Comparator.comparing(originVotes::get))
                                .orElse(null)))
                .toList();
    }

    private static long find(Map<Long, Long> parent, long id) {
        long root = id;
        while (parent.get(root) != root) {
            root = parent.get(root);
        }
        return root;
    }

    private static void union(Map<Long, Long> parent, long a, long b) {
        parent.put(find(parent, a), find(parent, b));
    }

    public List<RelatedIncident> related(long incidentId) {
        var incident = jdbc.query(
                "SELECT service_id, first_detected_at FROM incidents WHERE id = :id",
                new MapSqlParameterSource("id", incidentId),
                (rs, n) -> new Object[] {rs.getLong(1), rs.getTimestamp(2).toInstant()});
        if (incident.isEmpty()) {
            return List.of();
        }
        long serviceId = (Long) incident.getFirst()[0];
        Instant start = (Instant) incident.getFirst()[1];

        var params = new MapSqlParameterSource()
                .addValue("id", incidentId)
                .addValue("serviceId", serviceId)
                .addValue("from", Timestamp.from(start.minus(WINDOW)))
                .addValue("to", Timestamp.from(start.plus(WINDOW)))
                .addValue("min", MIN_SHARED_REQUESTS)
                .addValue("start", Timestamp.from(start));
        // For each candidate incident: the requests that both services logged as errors, and which
        // service logged first (first error log of each service per request).
        return jdbc.query("""
                WITH candidates AS (
                    SELECT i.id, i.title, r.type AS rule_type, i.status, i.service_id, s.name AS service_name,
                           i.first_detected_at
                    FROM incidents i JOIN services s ON s.id = i.service_id JOIN alert_rules r ON r.id = i.rule_id
                    WHERE i.id <> :id AND i.first_detected_at BETWEEN :from AND :to
                      AND s.organization_id = (SELECT organization_id FROM services WHERE id = :serviceId)
                      -- an incident resolved before this one started cannot explain it
                      AND (i.resolved_at IS NULL OR i.resolved_at > :start)
                ),
                mine AS (
                    SELECT request_id, min(ts) AS ts FROM log_events
                    WHERE service_id = :serviceId AND request_id IS NOT NULL AND level IN ('ERROR', 'WARN')
                      AND ts BETWEEN :from AND :to
                    GROUP BY request_id
                ),
                theirs AS (
                    SELECT l.service_id, l.request_id, min(l.ts) AS ts FROM log_events l
                    JOIN (SELECT DISTINCT service_id FROM candidates) c ON c.service_id = l.service_id
                    WHERE l.request_id IN (SELECT request_id FROM mine) AND l.level IN ('ERROR', 'WARN')
                      AND l.ts BETWEEN :from AND :to
                    GROUP BY l.service_id, l.request_id
                ),
                shared AS (
                    SELECT t.service_id,
                           count(*) AS shared,
                           count(*) FILTER (WHERE m.ts < t.ts) AS mine_first,
                           count(*) FILTER (WHERE t.ts < m.ts) AS theirs_first
                    FROM theirs t JOIN mine m ON m.request_id = t.request_id
                    GROUP BY t.service_id
                )
                SELECT c.id, c.title, c.rule_type, c.status, c.service_id, c.service_name, c.first_detected_at,
                       c.service_id = :serviceId AS same_service,
                       COALESCE(sh.shared, 0) AS shared,
                       COALESCE(sh.mine_first, 0) AS mine_first,
                       COALESCE(sh.theirs_first, 0) AS theirs_first
                FROM candidates c LEFT JOIN shared sh ON sh.service_id = c.service_id
                WHERE c.service_id = :serviceId OR COALESCE(sh.shared, 0) >= :min
                ORDER BY abs(EXTRACT(EPOCH FROM (c.first_detected_at - CAST(:start AS timestamptz)))), c.id
                """, params, (rs, n) -> {
            boolean sameService = rs.getBoolean("same_service");
            long mineFirst = rs.getLong("mine_first");
            long theirsFirst = rs.getLong("theirs_first");
            return new RelatedIncident(
                    rs.getLong("id"),
                    rs.getString("title"),
                    rs.getString("rule_type"),
                    rs.getString("status"),
                    rs.getLong("service_id"),
                    rs.getString("service_name"),
                    rs.getTimestamp("first_detected_at").toInstant(),
                    sameService,
                    sameService ? 0 : rs.getLong("shared"),
                    !sameService && theirsFirst > mineFirst,
                    !sameService && mineFirst > theirsFirst);
        });
    }
}
