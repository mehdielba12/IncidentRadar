package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.incidentradar.worker.rules.RuleEvaluationJob;
import com.incidentradar.worker.uptime.UptimeJob;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

/** Uptime checks against a local HTTP server, and the UPTIME rule opening then clearing an incident. */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "incidentradar.uptime.allow-private-targets=true"})
@ActiveProfiles("test")
@Import(UptimeTest.Postgres.class)
class UptimeTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Postgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17-alpine");
        }
    }

    private static HttpServer server;
    private static final AtomicInteger STATUS = new AtomicInteger(200);
    private static volatile String body = "<h1>Boutique ouverte</h1>";

    @Autowired
    private UptimeJob uptime;

    @Autowired
    private RuleEvaluationJob rules;

    @Autowired
    private JdbcTemplate jdbc;

    private long service;

    @BeforeAll
    static void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(STATUS.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private long check(String name, String url, String keyword, int timeoutMs) {
        return jdbc.queryForObject(
                "INSERT INTO uptime_checks (organization_id, service_id, name, url, keyword, interval_seconds, timeout_ms)"
                        + " VALUES (1, ?, ?, ?, ?, 30, ?) RETURNING id",
                Long.class,
                service,
                name,
                url,
                keyword,
                timeoutMs);
    }

    private List<Map<String, Object>> results(long check) {
        return jdbc.queryForList(
                "SELECT ok, status_code, error FROM uptime_results WHERE check_id = ? ORDER BY ts", check);
    }

    private List<String> openUptimeIncidents() {
        return jdbc.queryForList("""
                SELECT i.title FROM incidents i JOIN alert_rules r ON r.id = i.rule_id
                WHERE r.type = 'UPTIME' AND i.status <> 'RESOLVED'
                """, String.class);
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE uptime_results, uptime_checks, notification_outbox, incident_events, incidents, services"
                + " RESTART IDENTITY CASCADE");
        STATUS.set(200);
        body = "<h1>Boutique ouverte</h1>";
        service = jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, 'boutique', 'PRODUCTION') RETURNING id",
                Long.class);
    }

    @Test
    void aCheckRecordsStatusLatencyAndKeyword() {
        long ok = check("accueil", url("/"), "ouverte", 5000);
        long missing = check("panier", url("/"), "Panier", 5000);
        long slow = check("lent", url("/slow"), "", 500);
        long refused = check("fermé", "http://127.0.0.1:1/", "", 2000);
        // Generous timeout: a slow resolver must fail the lookup, not the deadline.
        long unknown = check("inconnu", "http://boutique.invalid/", "", 15000);

        assertThat(uptime.runDue(Instant.now())).isEqualTo(5);

        assertThat(results(ok)).singleElement().satisfies(r -> {
            assertThat(r.get("ok")).isEqualTo(true);
            assertThat(r.get("status_code")).isEqualTo(200);
        });
        assertThat(results(missing).getFirst().get("error")).isEqualTo("Mot-clé absent : Panier");
        assertThat(results(slow).getFirst().get("error")).asString().startsWith("Délai dépassé");
        assertThat(results(refused).getFirst().get("error")).isEqualTo("Connexion refusée");
        assertThat(results(unknown).getFirst().get("error")).isEqualTo("Hôte introuvable");
        // Not due again before its interval.
        assertThat(uptime.runDue(Instant.now())).isZero();
    }

    @Test
    void consecutiveFailuresOpenAnIncidentAndARecoveryClearsIt() {
        long check = check("accueil", url("/"), "", 5000);
        STATUS.set(503);
        Instant t = Instant.now();
        for (int i = 0; i < 2; i++) {
            uptime.runDue(t);
            t = t.plus(Duration.ofSeconds(31));
        }
        rules.evaluateAll(t);
        assertThat(openUptimeIncidents()).isEmpty(); // 2 failures, the rule wants 3

        uptime.runDue(t);
        rules.evaluateAll(t.plusSeconds(1));
        assertThat(openUptimeIncidents()).containsExactly("boutique ne répond plus aux vérifications externes");
        assertThat(jdbc.queryForObject("SELECT trigger_values::text FROM incidents", String.class))
                .contains("\"checks\": \"accueil\"", "\"lastStatus\": 503", "\"lastError\": \"HTTP 503\"");

        STATUS.set(200);
        t = t.plus(Duration.ofSeconds(31));
        uptime.runDue(t);
        rules.evaluateAll(t.plusSeconds(1));
        assertThat(jdbc.queryForList("SELECT type FROM incident_events ORDER BY id DESC LIMIT 1", String.class))
                .containsExactly("CONDITION_CLEARED");
        assertThat(results(check)).hasSize(4);
    }

    @Test
    void privateTargetsAreRefusedUnlessAllowed() {
        var strict = new UptimeJob(jdbc, false);
        long check = check("interne", url("/"), "", 5000);
        assertThat(strict.runDue(Instant.now())).isEqualTo(1);
        assertThat(results(check).getFirst().get("error")).asString().contains("private network");
    }
}
