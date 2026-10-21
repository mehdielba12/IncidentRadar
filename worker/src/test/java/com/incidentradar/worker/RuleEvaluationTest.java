package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.incidentradar.common.incident.DefaultRules;
import com.incidentradar.worker.retention.RetentionJob;
import com.incidentradar.worker.rules.RuleEvaluationJob;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Acceptance criteria 04 (the three rules open the expected incidents) and 05 (a continuous
 * anomaly does not open several identical incidents), against a real PostgreSQL.
 */
@SpringBootTest(properties = "spring.flyway.enabled=true")
@ActiveProfiles("test")
@Import(RuleEvaluationTest.Postgres.class)
class RuleEvaluationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Postgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17-alpine");
        }
    }

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Autowired
    private RuleEvaluationJob job;

    @Autowired
    private RetentionJob retention;

    @Autowired
    private JdbcTemplate jdbc;

    private long serviceId;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE notification_outbox, rate_limit_buckets, incident_events, incidents, log_events, request_metrics, heartbeats, deployments,"
                        + " ingestion_keys, services, users RESTART IDENTITY CASCADE");
        jdbc.update("DELETE FROM alert_rules WHERE organization_id <> 1");
        jdbc.update("DELETE FROM organizations WHERE id <> 1");
        jdbc.update(
                "UPDATE alert_rules SET enabled = TRUE, threshold = CASE type"
                        + " WHEN 'HIGH_ERROR_RATE' THEN 0.05 WHEN 'HIGH_LATENCY' THEN 1000 WHEN 'SILENT_SERVICE' THEN 60 ELSE 3 END");
        serviceId = service("catalogue");
        heartbeat(serviceId, NOW.minusSeconds(5)); // alive unless a test says otherwise
    }

    // --- data helpers -------------------------------------------------------------------------

    private long service(String name) {
        return jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, ?, 'PRODUCTION') RETURNING id",
                Long.class,
                name);
    }

    /** {@code count} requests in the last minute, the first {@code errors} of them answered 500. */
    private void requests(long service, int count, int errors, int durationMs) {
        var rows = new ArrayList<Object[]>();
        for (int i = 0; i < count; i++) {
            rows.add(new Object[] {
                service,
                UUID.randomUUID(),
                Timestamp.from(NOW.minusSeconds(1 + i % 60)),
                i < errors ? 500 : 200,
                durationMs
            });
        }
        jdbc.batchUpdate(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms)"
                        + " VALUES (?, ?, ?, '/api/products', ?, ?)",
                rows);
    }

    private void heartbeat(long service, Instant at) {
        jdbc.update(
                "INSERT INTO heartbeats (service_id, event_id, ts) VALUES (?, ?, ?)",
                service,
                UUID.randomUUID(),
                Timestamp.from(at));
    }

    private List<String> openIncidents() {
        return jdbc.queryForList(
                "SELECT r.type FROM incidents i JOIN alert_rules r ON r.id = i.rule_id WHERE i.status <> 'RESOLVED'"
                        + " ORDER BY r.type",
                String.class);
    }

    private List<String> events() {
        return jdbc.queryForList("SELECT type FROM incident_events ORDER BY id", String.class);
    }

    // --- rules ---------------------------------------------------------------------------------

    @Test
    void aSilenceKeepsMatchingIncidentsFromOpening() {
        long user = jdbc.queryForObject(
                "INSERT INTO users (organization_id, email, full_name, password_hash, role)"
                        + " VALUES (1, 'ops@example.com', 'Ops', 'x', 'ADMIN') RETURNING id",
                Long.class);
        jdbc.update(
                "INSERT INTO silences (organization_id, service_id, rule_type, starts_at, ends_at, created_by)"
                        + " VALUES (1, ?, 'HIGH_ERROR_RATE', ?, ?, ?)",
                serviceId,
                Timestamp.from(NOW.minusSeconds(60)),
                Timestamp.from(NOW.plusSeconds(3600)),
                user);
        requests(serviceId, 100, 10, 1500); // errors and latency

        job.evaluateAll(NOW);
        // The silence covers the error rule of this service only: latency still opens its incident.
        assertThat(openIncidents()).containsExactly("HIGH_LATENCY");

        jdbc.update("UPDATE silences SET cancelled_at = now()");
        job.evaluateAll(NOW);
        assertThat(openIncidents()).containsExactly("HIGH_ERROR_RATE", "HIGH_LATENCY");
    }

    @Test
    void eachOrganizationAppliesItsOwnRulesToItsOwnServices() {
        long acme = jdbc.queryForObject("INSERT INTO organizations (name) VALUES ('Acme') RETURNING id", Long.class);
        new NamedParameterJdbcTemplate(jdbc)
                .update(DefaultRules.INSERT_SQL, new MapSqlParameterSource("organizationId", acme));
        jdbc.update(
                "UPDATE alert_rules SET enabled = FALSE WHERE organization_id = ? AND type = 'HIGH_ERROR_RATE'", acme);
        long acmeCatalogue = jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (?, 'catalogue', 'PRODUCTION')"
                        + " RETURNING id",
                Long.class,
                acme);
        heartbeat(acmeCatalogue, NOW.minusSeconds(5));
        requests(serviceId, 100, 10, 50);
        requests(acmeCatalogue, 100, 10, 50);

        job.evaluateAll(NOW);
        // Acme turned the rule off: only the default organization's service gets an incident.
        assertThat(jdbc.queryForList("SELECT service_id FROM incidents", Long.class))
                .containsExactly(serviceId);

        jdbc.update("UPDATE alert_rules SET enabled = TRUE WHERE organization_id = ?", acme);
        job.evaluateAll(NOW);
        // Each incident comes from the rule of its service's organization, never from the other one's.
        assertThat(jdbc.queryForList(
                        "SELECT count(*) FROM incidents i JOIN services s ON s.id = i.service_id"
                                + " JOIN alert_rules r ON r.id = i.rule_id WHERE r.organization_id = s.organization_id",
                        Long.class))
                .containsExactly(2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM incidents", Long.class))
                .isEqualTo(2);
    }

    @Test
    void highErrorRateOpensAnIncident() {
        requests(serviceId, 100, 10, 50); // 10 % of 5xx > 5 %

        job.evaluateAll(NOW);

        assertThat(openIncidents()).containsExactly("HIGH_ERROR_RATE");
        var incident = jdbc.queryForMap("SELECT title, severity, trigger_values::text AS v FROM incidents");
        assertThat(incident.get("title")).isEqualTo("Taux d'erreurs 5xx élevé sur catalogue");
        assertThat(incident.get("severity")).isEqualTo("CRITICAL");
        assertThat((String) incident.get("v")).contains("\"errors\": 10", "\"requests\": 100");
        assertThat(events()).containsExactly("DETECTED");
    }

    @Test
    void errorRateAtOrBelowThresholdOrWithTooFewRequestsDoesNotAlert() {
        long quiet = service("quiet");
        heartbeat(quiet, NOW.minusSeconds(5));
        requests(serviceId, 100, 5, 50); // exactly 5 %: not above
        requests(quiet, 19, 19, 50); // 100 % errors but only 19 requests

        job.evaluateAll(NOW);

        assertThat(openIncidents()).isEmpty();
    }

    @Test
    void requestsOutsideTheWindowAreIgnored() {
        var rows = new ArrayList<Object[]>();
        for (int i = 0; i < 50; i++) {
            rows.add(new Object[] {serviceId, UUID.randomUUID(), Timestamp.from(NOW.minusSeconds(180))});
        }
        jdbc.batchUpdate(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms)"
                        + " VALUES (?, ?, ?, '/x', 500, 10)",
                rows);

        job.evaluateAll(NOW);

        assertThat(openIncidents()).isEmpty();
    }

    @Test
    void highLatencyOpensAnIncident() {
        requests(serviceId, 50, 0, 1500);

        job.evaluateAll(NOW);

        assertThat(openIncidents()).containsExactly("HIGH_LATENCY");
    }

    @Test
    void silentServiceOpensAnIncidentButANeverStartedServiceDoesNot() {
        jdbc.update("DELETE FROM heartbeats");
        heartbeat(serviceId, NOW.minusSeconds(90));
        service("never-started");

        job.evaluateAll(NOW);

        assertThat(openIncidents()).containsExactly("SILENT_SERVICE");
        assertThat(jdbc.queryForObject("SELECT title FROM incidents", String.class))
                .isEqualTo("Aucun heartbeat reçu de catalogue");
    }

    @Test
    void disabledRulesAndDisabledServicesAreNotEvaluated() {
        requests(serviceId, 100, 50, 50);
        jdbc.update("UPDATE alert_rules SET enabled = FALSE WHERE type = 'HIGH_ERROR_RATE'");
        long disabled = service("disabled");
        jdbc.update("UPDATE services SET active = FALSE WHERE id = ?", disabled);
        requests(disabled, 100, 0, 5000);

        job.evaluateAll(NOW);

        assertThat(openIncidents()).isEmpty();
    }

    // --- incident lifecycle ------------------------------------------------------------------------

    @Test
    void aContinuousAnomalyKeepsOneIncidentAndCountsDetections() {
        requests(serviceId, 100, 30, 50);

        for (int i = 0; i < 5; i++) {
            job.evaluateAll(NOW.plusSeconds(i));
        }

        assertThat(openIncidents()).containsExactly("HIGH_ERROR_RATE");
        var incident = jdbc.queryForMap("SELECT detection_count, first_detected_at, last_detected_at FROM incidents");
        assertThat(incident.get("detection_count")).isEqualTo(5);
        assertThat(((Timestamp) incident.get("last_detected_at")).toInstant()).isEqualTo(NOW.plusSeconds(4));
        assertThat(events()).containsExactly("DETECTED");
    }

    @Test
    void recordsWhenTheConditionClearsAndReturnsWhileTheIncidentIsOpen() {
        requests(serviceId, 100, 30, 50);
        job.evaluateAll(NOW);

        jdbc.update("DELETE FROM request_metrics");
        job.evaluateAll(NOW.plusSeconds(10));
        assertThat(jdbc.queryForObject("SELECT condition_active FROM incidents", Boolean.class))
                .isFalse();
        assertThat(openIncidents()).hasSize(1); // resolution is manual

        requests(serviceId, 100, 30, 50);
        job.evaluateAll(NOW.plusSeconds(20));

        assertThat(events()).containsExactly("DETECTED", "CONDITION_CLEARED", "CONDITION_RETURNED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM incidents", Long.class))
                .isEqualTo(1);
    }

    @Test
    void aProblemReturningAfterResolutionOpensANewIncident() {
        requests(serviceId, 100, 30, 50);
        job.evaluateAll(NOW);
        jdbc.update("UPDATE incidents SET status = 'RESOLVED', resolved_at = now()");

        job.evaluateAll(NOW.plusSeconds(10));

        assertThat(jdbc.queryForList("SELECT status FROM incidents ORDER BY id", String.class))
                .containsExactly("RESOLVED", "OPEN");
    }

    @Test
    void incidentNumbersHaveNoGapsWhateverTheNumberOfEvaluations() {
        requests(serviceId, 100, 30, 50);
        for (int i = 0; i < 5; i++) {
            job.evaluateAll(NOW.plusSeconds(i));
        }
        jdbc.update("UPDATE incidents SET status = 'RESOLVED'");
        job.evaluateAll(NOW.plusSeconds(10));

        assertThat(jdbc.queryForList("SELECT id FROM incidents ORDER BY id", Long.class))
                .containsExactly(1L, 2L);
    }

    @Test
    void concurrentEvaluationsNeverOpenDuplicates() throws Exception {
        requests(serviceId, 100, 30, 50);
        Callable<Boolean> evaluation = () -> job.evaluateAll(NOW);

        try (var pool = Executors.newFixedThreadPool(4)) {
            var results = pool.invokeAll(List.of(evaluation, evaluation, evaluation, evaluation));
            for (var result : results) {
                result.get();
            }
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM incidents", Long.class))
                .isEqualTo(1);
    }

    @Test
    void theDatabaseRejectsASecondOpenIncidentForTheSameServiceAndRule() {
        requests(serviceId, 100, 30, 50);
        job.evaluateAll(NOW);

        var duplicate = catchThrowable(() -> jdbc.update(
                "INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,"
                        + " trigger_values) SELECT service_id, rule_id, 'dup', severity, now(), now(), '{}'"
                        + " FROM incidents"));

        assertThat(duplicate).isInstanceOf(DuplicateKeyException.class);
    }

    // --- retention ---------------------------------------------------------------------------------

    @Test
    void retentionDeletesOnlyRawDataOlderThanSevenDays() {
        jdbc.update(
                "INSERT INTO log_events (service_id, event_id, ts, level, message) VALUES (?, ?, ?, 'INFO', 'old')",
                serviceId,
                UUID.randomUUID(),
                Timestamp.from(NOW.minus(Duration.ofDays(8))));
        jdbc.update(
                "INSERT INTO log_events (service_id, event_id, ts, level, message) VALUES (?, ?, ?, 'INFO', 'new')",
                serviceId,
                UUID.randomUUID(),
                Timestamp.from(NOW.minus(Duration.ofDays(6))));
        heartbeat(serviceId, NOW.minus(Duration.ofDays(9)));

        long deleted = retention.purge(NOW);

        assertThat(deleted).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT message FROM log_events", String.class))
                .containsExactly("new");
    }
}
