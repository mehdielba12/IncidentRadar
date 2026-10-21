package com.incidentradar.api.topology;

import com.incidentradar.api.metrics.RollupWatermark;
import com.incidentradar.api.metrics.TimeRange;
import com.incidentradar.common.metrics.ServiceCalls;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Discovers which service calls which, with no configuration.
 *
 * <p>The request id travels with each call (client-spring reuses an incoming {@code X-Request-Id}), and
 * every service measures the requests it handles. When two services measured the same request id, one
 * called the other: the caller is the closest service whose request encloses the call (see
 * {@link ServiceCalls#SQL}). Clocks of different hosts may drift slightly; with calls lasting milliseconds
 * and many requests per edge, the direction that dominates is the one kept.
 *
 * <p>The worker stores the calls per minute ({@code service_calls}); only the minutes it has not rolled up
 * yet, usually the last one or two, are computed here from raw requests. A 24-hour map reads a few
 * thousand rows instead of joining millions.
 */
@Service
@Transactional(readOnly = true)
public class TopologyService {

    /** Below this, a pair of services sharing ids is treated as noise (an id reused by chance). */
    static final int MIN_CALLS = 3;

    /**
     * @param calls       requests of the callee made on behalf of the caller during the period
     * @param failedCalls of those, the ones the callee answered with a 5xx
     */
    public record Edge(long callerId, long calleeId, long calls, long failedCalls) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final RollupWatermark watermark;

    public TopologyService(NamedParameterJdbcTemplate jdbc, RollupWatermark watermark) {
        this.jdbc = jdbc;
        this.watermark = watermark;
    }

    /** Calls between the services of one organization. */
    public List<Edge> edges(long organizationId, TimeRange range) {
        var counts = new LinkedHashMap<List<Long>, long[]>();
        var services = new HashSet<>(jdbc.queryForList(
                "SELECT id FROM services WHERE organization_id = :organizationId",
                new MapSqlParameterSource("organizationId", organizationId),
                Long.class));
        Instant rolledUntil = watermark.rolledUntil();
        Instant from = range.from().truncatedTo(ChronoUnit.MINUTES);
        if (rolledUntil != null && rolledUntil.isAfter(from)) {
            Instant until = range.to().isBefore(rolledUntil) ? range.to() : rolledUntil;
            jdbc.query(
                    """
                    SELECT caller_id, callee_id, sum(calls) AS calls, sum(failed) AS failed FROM service_calls
                    WHERE minute >= :from AND minute < :to
                      AND caller_id IN (SELECT id FROM services WHERE organization_id = :organizationId)
                    GROUP BY caller_id, callee_id
                    """,
                    new MapSqlParameterSource()
                            .addValue("from", Timestamp.from(from))
                            .addValue("to", Timestamp.from(until))
                            .addValue("organizationId", organizationId),
                    rs -> {
                        add(
                                counts,
                                rs.getLong("caller_id"),
                                rs.getLong("callee_id"),
                                rs.getLong("calls"),
                                rs.getLong("failed"));
                    });
        }
        Instant liveFrom = rolledUntil == null || rolledUntil.isBefore(range.from()) ? range.from() : rolledUntil;
        if (liveFrom.isBefore(range.to())) {
            jdbc.getJdbcTemplate()
                    .query(
                            "SELECT caller, callee, count(*) AS calls, count(*) FILTER (WHERE http_status >= 500)"
                                    + " AS failed FROM (" + ServiceCalls.SQL + ") calls GROUP BY caller, callee",
                            rs -> {
                                add(
                                        counts,
                                        rs.getLong("caller"),
                                        rs.getLong("callee"),
                                        rs.getLong("calls"),
                                        rs.getLong("failed"));
                            },
                            Timestamp.from(liveFrom),
                            Timestamp.from(range.to().plus(ServiceCalls.CALLER_SLACK)),
                            Timestamp.from(liveFrom),
                            Timestamp.from(range.to()));
        }

        List<Edge> found = counts.entrySet().stream()
                .filter(e -> e.getValue()[0] >= MIN_CALLS)
                .filter(e -> services.contains(e.getKey().get(0)))
                .map(e -> new Edge(e.getKey().get(0), e.getKey().get(1), e.getValue()[0], e.getValue()[1]))
                .sorted((a, b) -> a.callerId() != b.callerId()
                        ? Long.compare(a.callerId(), b.callerId())
                        : Long.compare(a.calleeId(), b.calleeId()))
                .toList();
        // Two services calling each other is possible; a pair seen in both directions because of clock
        // drift is not. Keep a reverse edge only when it is not dwarfed by the main direction.
        return found.stream()
                .filter(e -> found.stream()
                        .noneMatch(o -> o.callerId() == e.calleeId()
                                && o.calleeId() == e.callerId()
                                && o.calls() > 10 * e.calls()))
                .toList();
    }

    private static void add(Map<List<Long>, long[]> counts, long caller, long callee, long calls, long failed) {
        long[] total = counts.computeIfAbsent(List.of(caller, callee), k -> new long[2]);
        total[0] += calls;
        total[1] += failed;
    }
}
