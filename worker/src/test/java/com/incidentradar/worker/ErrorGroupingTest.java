package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.incidentradar.worker.errors.ErrorGroupingJob;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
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

/** ERROR logs grouped by fingerprint, with counts, versions, and regressions of fixed errors. */
@SpringBootTest(properties = "spring.flyway.enabled=true")
@ActiveProfiles("test")
@Import(ErrorGroupingTest.Postgres.class)
class ErrorGroupingTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Postgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17-alpine");
        }
    }

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    private static final String TRACE = "java.net.SocketTimeoutException: Read timed out\n"
            + "\tat java.base/sun.nio.ch.NioSocketImpl.timedRead(NioSocketImpl.java:278)\n"
            + "\tat com.shop.payment.PaymentClient.charge(PaymentClient.java:42)\n";

    @Autowired
    private ErrorGroupingJob job;

    @Autowired
    private JdbcTemplate jdbc;

    private long service;

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE error_groups, log_events, deployments, services RESTART IDENTITY CASCADE");
        jdbc.update("UPDATE error_grouping_cursor SET last_log_id = 0");
        service = jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, 'paiements', 'PRODUCTION') RETURNING id",
                Long.class);
    }

    private void log(String level, String message, String type, String trace, Instant at) {
        jdbc.update(
                "INSERT INTO log_events (service_id, event_id, ts, level, message, exception_type, stack_trace)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                service,
                UUID.randomUUID(),
                Timestamp.from(at),
                level,
                message,
                type,
                trace);
    }

    private void deploy(String version, Instant at) {
        jdbc.update(
                "INSERT INTO deployments (service_id, event_id, ts, version) VALUES (?, ?, ?, ?)",
                service,
                UUID.randomUUID(),
                Timestamp.from(at),
                version);
    }

    private Map<String, Object> group(String titleStart) {
        return jdbc.queryForMap("SELECT * FROM error_groups WHERE title LIKE ?", titleStart + "%");
    }

    @Test
    void errorsAreGroupedCountedAndDatedWithTheirVersion() {
        deploy("3.1.0", NOW.minusSeconds(3600));
        log("ERROR", "Payment 12 failed", "java.net.SocketTimeoutException", TRACE, NOW.minusSeconds(600));
        deploy("3.2.0", NOW.minusSeconds(300));
        log("ERROR", "Payment 98 failed", "java.net.SocketTimeoutException", TRACE, NOW.minusSeconds(60));
        log("ERROR", "Stock 4 negative", null, null, NOW.minusSeconds(30));
        log("WARN", "Slow query 900 ms", null, null, NOW.minusSeconds(20)); // not an error

        assertThat(job.groupNew()).isEqualTo(3);
        assertThat(job.groupNew()).isZero(); // each log once

        var payment = group("SocketTimeoutException");
        assertThat(payment.get("occurrences")).isEqualTo(2L);
        assertThat(payment.get("culprit")).isEqualTo("com.shop.payment.PaymentClient.charge");
        assertThat(payment.get("first_version")).isEqualTo("3.1.0");
        assertThat(payment.get("last_version")).isEqualTo("3.2.0");
        assertThat(payment.get("sample_message")).isEqualTo("Payment 98 failed");
        assertThat(group("Stock").get("occurrences")).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM log_events WHERE error_group_id IS NOT NULL", Long.class))
                .isEqualTo(3L);
    }

    @Test
    void aFixedErrorThatHappensAgainIsARegression() {
        log("ERROR", "Payment 1 failed", "java.net.SocketTimeoutException", TRACE, NOW.minusSeconds(600));
        job.groupNew();
        jdbc.update(
                "UPDATE error_groups SET status = 'RESOLVED', resolved_at = ?", Timestamp.from(NOW.minusSeconds(300)));

        log("ERROR", "Payment 2 failed", "java.net.SocketTimeoutException", TRACE, NOW.minusSeconds(10));
        job.groupNew();

        var payment = group("SocketTimeoutException");
        assertThat(payment.get("status")).isEqualTo("UNRESOLVED");
        assertThat(payment.get("regressed_at")).isNotNull();
        assertThat(payment.get("resolved_at")).isNull();
        assertThat(payment.get("occurrences")).isEqualTo(2L);
    }

    @Test
    void anIgnoredErrorStaysIgnored() {
        log("ERROR", "Noise 1", null, null, NOW.minusSeconds(60));
        job.groupNew();
        jdbc.update("UPDATE error_groups SET status = 'IGNORED'");
        log("ERROR", "Noise 2", null, null, NOW.minusSeconds(5));
        job.groupNew();
        assertThat(group("Noise").get("status")).isEqualTo("IGNORED");
        assertThat(group("Noise").get("occurrences")).isEqualTo(2L);
    }
}
