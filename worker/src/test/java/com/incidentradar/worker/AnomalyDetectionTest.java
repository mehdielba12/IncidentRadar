package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.incidentradar.worker.rules.RuleEvaluationJob;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Statistical rule: each service is compared with its own previous hour. A change a fixed threshold
 * misses (latency from ~100 ms to ~400 ms, under the 1 s rule) or a traffic collapse is detected; normal
 * variation is not.
 */
@SpringBootTest(properties = "spring.flyway.enabled=true")
@ActiveProfiles("test")
@Import(RuleEvaluationTest.Postgres.class)
class AnomalyDetectionTest {

    private static final Instant NOW =
            Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(30);

    @Autowired
    private RuleEvaluationJob job;

    @Autowired
    private JdbcTemplate jdbc;

    private long serviceId;
    private final Random random = new Random(42);

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE notification_outbox, incident_events, incidents, request_metrics, heartbeats,"
                + " services RESTART IDENTITY CASCADE");
        // Only the statistical rule, with its default threshold of 3 standard deviations.
        jdbc.update(
                "UPDATE alert_rules SET enabled = (type = 'ANOMALY'), threshold = CASE type WHEN 'HIGH_ERROR_RATE' THEN 0.05"
                        + " WHEN 'HIGH_LATENCY' THEN 1000 WHEN 'SILENT_SERVICE' THEN 60 ELSE 3 END");
        serviceId = jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, 'catalogue', 'PRODUCTION') RETURNING id",
                Long.class);
    }

    /** Requests spread over [from, to) seconds before NOW, durations around `durationMs`. */
    private void traffic(int secondsAgoFrom, int secondsAgoTo, int perMinute, int durationMs) {
        var rows = new ArrayList<Object[]>();
        for (int s = secondsAgoFrom; s > secondsAgoTo; s -= 60) {
            for (int i = 0; i < perMinute; i++) {
                int jitter = (int) (durationMs * 0.1 * random.nextGaussian());
                rows.add(new Object[] {
                    serviceId,
                    UUID.randomUUID(),
                    Timestamp.from(NOW.minusSeconds(s - (60L * i / perMinute))),
                    Math.max(1, durationMs + jitter)
                });
            }
        }
        jdbc.batchUpdate(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms)"
                        + " VALUES (?, ?, ?, '/api/products', 200, ?)",
                rows);
    }

    private List<String> anomalies() {
        return jdbc.queryForList(
                "SELECT trigger_values->>'signal' FROM incidents i JOIN alert_rules r ON r.id = i.rule_id"
                        + " WHERE r.type = 'ANOMALY'",
                String.class);
    }

    @Test
    void steadyTrafficRaisesNothing() {
        traffic(62 * 60, 0, 30, 100);

        job.evaluateAll(NOW);

        assertThat(anomalies()).isEmpty();
    }

    @Test
    void aLatencyRiseFarAboveTheUsualLevelIsDetectedBelowTheFixedThreshold() {
        traffic(62 * 60, 120, 30, 100); // previous hour: ~100 ms
        traffic(120, 0, 30, 400); // now: ~400 ms, under the 1 s "Latence élevée" rule

        job.evaluateAll(NOW);

        assertThat(anomalies()).containsExactly("latency");
        assertThat(jdbc.queryForObject("SELECT title FROM incidents", String.class))
                .isEqualTo("Comportement inhabituel sur catalogue");
    }

    @Test
    void aTrafficCollapseIsDetected() {
        traffic(62 * 60, 120, 30, 100); // previous hour: 30 requests/min
        traffic(120, 0, 3, 100); // now: 3 requests/min, the service still answers

        job.evaluateAll(NOW);

        assertThat(anomalies()).containsExactly("traffic");
    }

    @Test
    void withoutEnoughHistoryTheRuleStaysSilent() {
        traffic(10 * 60, 120, 30, 100); // only 8 minutes of history
        traffic(120, 0, 30, 900);

        job.evaluateAll(NOW);

        assertThat(anomalies()).isEmpty();
    }

    @Test
    void aSmallVariationOfARegularServiceIsNotAnAnomaly() {
        traffic(62 * 60, 120, 30, 100);
        traffic(120, 0, 30, 130); // +30 %: noticeable but not anomalous

        job.evaluateAll(NOW);

        assertThat(anomalies()).isEmpty();
    }
}
