package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.incidentradar.worker.retention.RollupJob;
import com.incidentradar.worker.rules.RuleEvaluationJob;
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
 * Error budget burn rate, for a service whose SLO allows 1 % of failed requests: the incident opens only
 * when the last hour and its last 5 minutes both burn more than 14.4 times the budget. And the per-minute
 * rollups behind the 28-day SLO views.
 */
@SpringBootTest(properties = "spring.flyway.enabled=true")
@ActiveProfiles("test")
@Import(RuleEvaluationTest.Postgres.class)
class SloTest {

    private static final Instant NOW =
            Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(30);

    @Autowired
    private RuleEvaluationJob job;

    @Autowired
    private RollupJob rollup;

    @Autowired
    private JdbcTemplate jdbc;

    private long withSlo;
    private long withoutSlo;

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE notification_outbox, incident_events, incidents, request_minutes, slos, request_metrics,"
                + " heartbeats, services RESTART IDENTITY CASCADE");
        jdbc.update("UPDATE alert_rules SET enabled = (type = 'SLO_BURN'), threshold = CASE type WHEN 'HIGH_ERROR_RATE'"
                + " THEN 0.05 WHEN 'HIGH_LATENCY' THEN 1000 WHEN 'SILENT_SERVICE' THEN 60 WHEN 'SLO_BURN' THEN 14.4"
                + " ELSE 3 END");
        withSlo = service("paiements");
        withoutSlo = service("recherche");
        jdbc.update("INSERT INTO slos (service_id, objective) VALUES (?, 0.99)", withSlo);
    }

    private long service(String name) {
        return jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, ?, 'PRODUCTION') RETURNING id",
                Long.class,
                name);
    }

    /** 100 requests per minute (within its first 25 s) between the two minute offsets before NOW, the given share failing. */
    private void traffic(long serviceId, int minutesAgoFrom, int minutesAgoTo, double failing) {
        var rows = new ArrayList<Object[]>();
        for (int m = minutesAgoFrom; m > minutesAgoTo; m--) {
            for (int i = 0; i < 100; i++) {
                Instant at = NOW.minusSeconds(m * 60L).plusMillis(i * 250L);
                rows.add(
                        new Object[] {serviceId, UUID.randomUUID(), Timestamp.from(at), i < failing * 100 ? 500 : 200});
            }
        }
        jdbc.batchUpdate(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms)"
                        + " VALUES (?, ?, ?, '/pay', ?, 40)",
                rows);
    }

    private List<String> openIncidents() {
        return jdbc.queryForList(
                "SELECT s.name FROM incidents i JOIN services s ON s.id = i.service_id WHERE i.status = 'OPEN'",
                String.class);
    }

    @Test
    void aSustainedFastBurnOpensAnIncident() {
        traffic(withSlo, 60, 0, 0.2); // 20 % of errors for an hour: burn rate 20
        traffic(withoutSlo, 60, 0, 0.2); // same errors, but no SLO: not this rule's business
        job.evaluateAll(NOW);
        assertThat(openIncidents()).containsExactly("paiements");
        String trigger = jdbc.queryForObject("SELECT trigger_values::text FROM incidents", String.class);
        assertThat(trigger).contains("\"burnRate\": 20", "\"objective\": 0.99");
    }

    @Test
    void aShortSpikeAloneDoesNotAlert() {
        traffic(withSlo, 60, 3, 0); // a quiet hour,
        traffic(withSlo, 3, 0, 1); // then 3 minutes of total failure: short window burns, the hour does not
        job.evaluateAll(NOW);
        assertThat(openIncidents()).isEmpty();
    }

    @Test
    void aBurnThatStoppedNoLongerAlerts() {
        traffic(withSlo, 60, 5, 0.2); // 55 minutes at 20 %,
        traffic(withSlo, 5, 0, 0); // but fixed 5 minutes ago: the hour still burns, the last 5 minutes do not
        job.evaluateAll(NOW);
        assertThat(openIncidents()).isEmpty();
    }

    @Test
    void requestsAreRolledUpPerMinuteIdempotently() {
        traffic(withSlo, 3, 0, 0.1);
        int first = rollup.rollUp(NOW);
        assertThat(first).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT sum(requests) FROM request_minutes", Long.class))
                .isEqualTo(300);
        assertThat(jdbc.queryForObject("SELECT sum(errors) FROM request_minutes", Long.class))
                .isEqualTo(30);

        // A late event for a closed minute is counted by the next run; nothing is counted twice.
        jdbc.update(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms)"
                        + " VALUES (?, ?, ?, '/pay', 503, 40)",
                withSlo,
                UUID.randomUUID(),
                Timestamp.from(NOW.minusSeconds(150)));
        rollup.rollUp(NOW);
        assertThat(jdbc.queryForObject("SELECT sum(requests) FROM request_minutes", Long.class))
                .isEqualTo(301);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM request_minutes", Long.class))
                .isEqualTo(3);
    }
}
