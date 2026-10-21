package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.incidentradar.worker.retention.RollupJob;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * The per-minute rollups: a latency histogram per service and minute, and the calls between services. A
 * gateway calls commandes, which calls the catalogue, all three measuring the same request id: the map
 * must show gateway → commandes → catalogue, not also gateway → catalogue.
 */
@SpringBootTest(properties = "spring.flyway.enabled=true")
@ActiveProfiles("test")
@Import(RuleEvaluationTest.Postgres.class)
class RollupTest {

    private static final Instant NOW =
            Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(30);

    @Autowired
    private RollupJob rollup;

    @Autowired
    private JdbcTemplate jdbc;

    private long gateway;
    private long commandes;
    private long catalogue;

    @BeforeEach
    void chainOfCalls() {
        jdbc.execute("TRUNCATE service_calls, request_minutes, request_metrics, services RESTART IDENTITY CASCADE");
        gateway = service("gateway");
        commandes = service("commandes");
        catalogue = service("catalogue");

        // 20 orders two minutes ago: gateway [0, 80 ms], commandes [10, 60 ms], catalogue [20, 40 ms].
        var rows = new ArrayList<Object[]>();
        for (int i = 0; i < 20; i++) {
            Instant start = NOW.minusSeconds(120).plusMillis(i * 1000L);
            String id = "order-" + i;
            boolean failed = i < 5;
            rows.add(request(gateway, start.plusMillis(80), failed ? 502 : 200, 80, id));
            rows.add(request(commandes, start.plusMillis(60), failed ? 502 : 200, 50, id));
            rows.add(request(catalogue, start.plusMillis(40), failed ? 500 : 200, i == 19 ? 2500 : 20, id));
        }
        jdbc.batchUpdate(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms, request_id)"
                        + " VALUES (?, ?, ?, '/x', ?, ?, ?)",
                rows);
    }

    private long service(String name) {
        return jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, ?, 'PRODUCTION') RETURNING id",
                Long.class,
                name);
    }

    private static Object[] request(long serviceId, Instant end, int status, int durationMs, String requestId) {
        return new Object[] {serviceId, UUID.randomUUID(), Timestamp.from(end), status, durationMs, requestId};
    }

    @Test
    void eachCallIsAttributedToItsDirectCaller() {
        rollup.rollUp(NOW);
        List<String> calls = jdbc.queryForList(
                "SELECT caller_id || '->' || callee_id || ':' || sum(calls) || '/' || sum(failed)"
                        + " FROM service_calls GROUP BY caller_id, callee_id HAVING sum(calls) >= 3 ORDER BY 1",
                String.class);
        assertThat(calls).containsExactly(gateway + "->" + commandes + ":20/5", commandes + "->" + catalogue + ":19/5");
        // The 20th catalogue request lasted 2.5 s, longer than its callers: it is not one of their calls. It
        // even encloses a gateway request: a single call the other way, which the map ignores (under 3 calls).
    }

    @Test
    void eachMinuteKeepsALatencyHistogram() {
        rollup.rollUp(NOW);
        // Catalogue, the minute of the orders: 19 requests in (10, 25] ms and one in (2000, 3000].
        String histogram = jdbc.queryForObject(
                "SELECT latency_buckets::text FROM request_minutes WHERE service_id = ?", String.class, catalogue);
        assertThat(histogram).isEqualTo("{0,0,19,0,0,0,0,0,0,0,0,0,0,0,1,0,0,0}");
    }

    @Test
    void minutesRolledUpBeforeHistogramsExistedAreCompletedLater() {
        // An upgrade: a minute half an hour ago was rolled up by an older version (no histogram), and the
        // last minute too, so the normal run (the last 10 minutes) does not reach it.
        Instant old = NOW.minusSeconds(1800);
        jdbc.update(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms)"
                        + " VALUES (?, ?, ?, '/x', 200, 30)",
                catalogue,
                UUID.randomUUID(),
                Timestamp.from(old));
        jdbc.update(
                "INSERT INTO request_minutes (service_id, minute, requests, errors) VALUES (?, date_trunc('minute', CAST(? AS timestamptz)), 1, 0)",
                catalogue,
                Timestamp.from(old));
        jdbc.update(
                "INSERT INTO request_minutes (service_id, minute, requests, errors, latency_buckets) VALUES (?, ?, 1, 0, '{}')",
                gateway,
                Timestamp.from(NOW.truncatedTo(ChronoUnit.MINUTES).minusSeconds(60)));

        rollup.rollUp(NOW);
        assertThat(jdbc.queryForObject(
                        "SELECT latency_buckets[4] FROM request_minutes WHERE minute = date_trunc('minute', CAST(? AS timestamptz))",
                        Integer.class,
                        Timestamp.from(old)))
                .isEqualTo(1); // 30 ms: the (25, 50] bucket
        assertThat(jdbc.queryForObject("SELECT sum(calls) FROM service_calls", Long.class))
                .isEqualTo(40);
    }

    @Test
    void aSecondRunRewritesTheSameCallsWithoutDuplicates() {
        rollup.rollUp(NOW);
        rollup.rollUp(NOW);
        assertThat(jdbc.queryForObject("SELECT sum(calls) FROM service_calls", Long.class))
                .isEqualTo(40);
    }
}
