package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.incidentradar.worker.rules.RuleEvaluationJob;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The four kinds of custom rules, and their scope to one service. */
@SpringBootTest(properties = "spring.flyway.enabled=true")
@ActiveProfiles("test")
@Import(CustomRuleTest.Postgres.class)
class CustomRuleTest {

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
    private JdbcTemplate jdbc;

    private long paiements;
    private long stock;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE notification_outbox, incident_events, incidents, error_groups, log_events, request_metrics,"
                        + " heartbeats, services RESTART IDENTITY CASCADE");
        jdbc.update("DELETE FROM alert_rules WHERE type = 'CUSTOM'");
        // Only the custom rules are evaluated here.
        jdbc.update("UPDATE alert_rules SET enabled = FALSE WHERE type <> 'CUSTOM'");
        paiements = service("paiements");
        stock = service("stock");
    }

    private long service(String name) {
        return jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, ?, 'PRODUCTION') RETURNING id",
                Long.class,
                name);
    }

    private void rule(
            String name, String kind, Long serviceId, String pattern, String level, double threshold, int minRequests) {
        jdbc.update("""
                INSERT INTO alert_rules (organization_id, type, custom_kind, name, service_id, pattern, log_level, threshold,
                                         window_seconds, min_requests, severity, enabled)
                VALUES (1, 'CUSTOM', ?, ?, ?, ?, ?, ?, 300, ?, 'CRITICAL', TRUE)
                """, kind, name, serviceId, pattern, level, threshold, minRequests);
    }

    private void log(long service, String level, String message) {
        jdbc.update(
                "INSERT INTO log_events (service_id, event_id, ts, level, message) VALUES (?, ?, ?, ?, ?)",
                service,
                UUID.randomUUID(),
                Timestamp.from(NOW.minusSeconds(30)),
                level,
                message);
    }

    private void requests(long service, String route, int count, int errors, int durationMs) {
        for (int i = 0; i < count; i++) {
            jdbc.update(
                    "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms) VALUES (?, ?, ?, ?, ?, ?)",
                    service,
                    UUID.randomUUID(),
                    Timestamp.from(NOW.minusSeconds(20)),
                    route,
                    i < errors ? 503 : 200,
                    durationMs);
        }
    }

    private List<String> openTitles() {
        return jdbc.queryForList("SELECT title FROM incidents WHERE status <> 'RESOLVED' ORDER BY title", String.class);
    }

    @Test
    void aLogPatternOpensAnIncidentOnceItsCountIsReached() {
        rule("OutOfMemory", "LOG_PATTERN", null, "outofmemory", "ERROR", 2, 1);
        log(paiements, "ERROR", "java.lang.OutOfMemoryError: Java heap space");
        log(paiements, "WARN", "Heap close to OutOfMemory"); // not ERROR
        job.evaluateAll(NOW);
        assertThat(openTitles()).isEmpty();

        log(paiements, "ERROR", "Another OutOfMemoryError");
        job.evaluateAll(NOW);
        assertThat(openTitles()).containsExactly("OutOfMemory sur paiements");
        assertThat(jdbc.queryForObject("SELECT trigger_values::text FROM incidents", String.class))
                .contains("\"kind\": \"LOG_PATTERN\"", "\"matches\": 2", "Another OutOfMemoryError");
    }

    @Test
    void routeRulesWatchOneRouteOnlyAndRespectTheirScope() {
        rule("Checkout lent", "ROUTE_LATENCY", null, "/api/checkout", null, 800, 10);
        rule("Paiement en échec", "ROUTE_ERROR_RATE", stock, "/api/pay", null, 0.1, 10);
        requests(paiements, "/api/checkout", 20, 0, 1200);
        requests(paiements, "/api/products", 20, 0, 5000); // another route
        requests(paiements, "/api/pay", 20, 10, 50); // failing, but the rule targets stock
        requests(stock, "/api/pay", 20, 5, 50);

        job.evaluateAll(NOW);
        assertThat(openTitles()).containsExactly("Checkout lent sur paiements", "Paiement en échec sur stock");
    }

    @Test
    void aNewErrorGroupOpensAnIncident() {
        rule("Nouvelle erreur", "NEW_ERROR", null, "", null, 1, 1);
        jdbc.update(
                """
                INSERT INTO error_groups (service_id, fingerprint, title, occurrences, first_seen, last_seen, sample_message)
                VALUES (?, 'a', 'Old error', 50, ?, ?, 'x'), (?, 'b', 'NullPointerException : cart is null', 2, ?, ?, 'x')
                """,
                stock,
                Timestamp.from(NOW.minus(2, ChronoUnit.DAYS)),
                Timestamp.from(NOW),
                paiements,
                Timestamp.from(NOW.minusSeconds(60)),
                Timestamp.from(NOW));
        job.evaluateAll(NOW);
        assertThat(openTitles()).containsExactly("Nouvelle erreur sur paiements");
        assertThat(jdbc.queryForObject("SELECT trigger_values::text FROM incidents", String.class))
                .contains("NullPointerException : cart is null");
    }

    @Test
    void aSilenceOfCustomRulesCoversThem() {
        rule("OutOfMemory", "LOG_PATTERN", null, "OutOfMemory", null, 1, 1);
        long user = jdbc.queryForObject(
                "INSERT INTO users (organization_id, email, full_name, password_hash, role)"
                        + " VALUES (1, 'ops@example.com', 'Ops', 'x', 'ADMIN') RETURNING id",
                Long.class);
        jdbc.update(
                "INSERT INTO silences (organization_id, rule_type, starts_at, ends_at, created_by) VALUES (1, 'CUSTOM', ?, ?, ?)",
                Timestamp.from(NOW.minusSeconds(60)),
                Timestamp.from(NOW.plusSeconds(600)),
                user);
        log(paiements, "ERROR", "OutOfMemoryError");
        job.evaluateAll(NOW);
        assertThat(openTitles()).isEmpty();
        jdbc.update("DELETE FROM silences");
        jdbc.update("DELETE FROM users WHERE id = ?", user);
    }

    private void metric(long service, String name, double value, Instant at) {
        jdbc.update(
                "INSERT INTO metric_points (service_id, event_id, ts, name, value) VALUES (?, ?, ?, ?, ?)",
                service,
                UUID.randomUUID(),
                Timestamp.from(at),
                name,
                value);
    }

    @Test
    void businessMetricsAlertWhenTheyFallRiseOrDropAgainstTheDayBefore() {
        jdbc.update("TRUNCATE metric_points, metric_definitions");
        // Yesterday at the same time: 40 orders in the window on paiements, 2 on stock.
        for (int i = 0; i < 40; i++) {
            metric(paiements, "orders", 1, NOW.minusSeconds(86_400 + 60));
        }
        metric(stock, "orders", 1, NOW.minusSeconds(86_400 + 60));
        metric(stock, "orders", 1, NOW.minusSeconds(86_400 + 60));
        // Now: 4 orders on paiements (-90 %), none on stock (but its baseline is too small to alert).
        for (int i = 0; i < 4; i++) {
            metric(paiements, "orders", 1, NOW.minusSeconds(60));
        }
        rule("Commandes en chute", "METRIC_DROP", null, "orders", null, 0.5, 10);
        rule("Peu de commandes", "METRIC_BELOW", stock, "orders", null, 1, 1);
        rule("Paniers élevés", "METRIC_ABOVE", null, "cart_value", null, 1000, 1);
        // A gauge: the average counts, not the sum.
        jdbc.update(
                "INSERT INTO metric_definitions (service_id, name, aggregation) VALUES (?, 'cart_value', 'AVG')",
                paiements);
        metric(paiements, "cart_value", 900, NOW.minusSeconds(30));
        metric(paiements, "cart_value", 1300, NOW.minusSeconds(20));

        job.evaluateAll(NOW);
        assertThat(openTitles())
                .containsExactly(
                        "Commandes en chute sur paiements",
                        "Paniers élevés sur paiements",
                        "Peu de commandes sur stock");
        assertThat(jdbc.queryForObject(
                        "SELECT trigger_values::text FROM incidents WHERE title LIKE 'Commandes%'", String.class))
                .contains("\"value\": 4.0000", "\"baseline\": 40.0000", "\"drop\": 0.9000");
    }
}
