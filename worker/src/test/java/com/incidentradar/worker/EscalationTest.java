package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.incidentradar.worker.oncall.EscalationJob;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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

/** Paging the person on call, then escalating while nobody takes the incident in charge. */
@SpringBootTest(properties = "spring.flyway.enabled=true")
@ActiveProfiles("test")
@Import(EscalationTest.Postgres.class)
class EscalationTest {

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
    private EscalationJob job;

    @Autowired
    private JdbcTemplate jdbc;

    private long incident;

    private long user(String name, String role) {
        return jdbc.queryForObject(
                "INSERT INTO users (organization_id, email, full_name, password_hash, role) VALUES (1, ?, ?, 'x', ?) RETURNING id",
                Long.class,
                name.toLowerCase() + "@example.com",
                name,
                role);
    }

    @BeforeEach
    void rotation() {
        jdbc.execute("TRUNCATE notification_outbox, incident_events, incidents, oncall_members, services, users"
                + " RESTART IDENTITY CASCADE");
        long nadia = user("Nadia", "DEVELOPER");
        long omar = user("Omar", "DEVELOPER");
        user("Sara", "ADMIN");
        user("Yacine", "ADMIN");
        jdbc.update(
                "INSERT INTO oncall_members (organization_id, user_id, position) VALUES (1, ?, 0), (1, ?, 1)",
                nadia,
                omar);
        // Nadia's shift started an hour ago; escalation after 10 minutes.
        jdbc.update(
                "UPDATE organizations SET oncall_rotation_days = 7, oncall_anchor = ?, escalation_enabled = TRUE,"
                        + " escalation_minutes = 10 WHERE id = 1",
                Timestamp.from(NOW.minus(Duration.ofHours(1))));
        long service = jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, 'catalogue', 'PRODUCTION') RETURNING id",
                Long.class);
        incident = jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at, trigger_values)
                SELECT ?, id, 'x', 'CRITICAL', ?, ?, '{}' FROM alert_rules WHERE organization_id = 1 AND type = 'HIGH_ERROR_RATE'
                RETURNING id
                """, Long.class, service, Timestamp.from(NOW), Timestamp.from(NOW));
    }

    private List<String> recipients(String kind) {
        return jdbc.queryForList(
                "SELECT recipient_name FROM notification_outbox WHERE kind = ? ORDER BY id", String.class, kind);
    }

    @Test
    void theOnCallPersonIsPagedThenTheNextOneThenTheAdministrators() {
        assertThat(job.escalate(NOW)).isEqualTo(1);
        assertThat(recipients("PAGED")).containsExactly("Nadia");

        assertThat(job.escalate(NOW.plus(Duration.ofMinutes(5)))).isZero(); // too early
        assertThat(job.escalate(NOW.plus(Duration.ofMinutes(11)))).isEqualTo(1);
        assertThat(recipients("ESCALATED")).containsExactly("Omar");

        assertThat(job.escalate(NOW.plus(Duration.ofMinutes(22)))).isEqualTo(1);
        assertThat(recipients("ESCALATED")).containsExactly("Omar", "Sara", "Yacine");
        assertThat(job.escalate(NOW.plus(Duration.ofHours(2)))).isZero(); // the last level

        assertThat(jdbc.queryForList(
                        "SELECT type FROM incident_events WHERE incident_id = ? ORDER BY id", String.class, incident))
                .containsExactly("PAGED", "ESCALATED", "ESCALATED");
        assertThat(jdbc.queryForObject("SELECT escalation_level FROM incidents", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void takingTheIncidentStopsTheEscalation() {
        job.escalate(NOW);
        jdbc.update("UPDATE incidents SET status = 'IN_PROGRESS'");
        assertThat(job.escalate(NOW.plus(Duration.ofMinutes(30)))).isZero();
        assertThat(recipients("ESCALATED")).isEmpty();
    }

    @Test
    void withoutEscalationOnlyTheOnCallPersonIsPaged() {
        jdbc.update("UPDATE organizations SET escalation_enabled = FALSE");
        job.escalate(NOW);
        assertThat(job.escalate(NOW.plus(Duration.ofHours(1)))).isZero();
        assertThat(recipients("PAGED")).containsExactly("Nadia");
        assertThat(recipients("ESCALATED")).isEmpty();
    }

    @Test
    void organizationsWithoutRotationAreLeftAlone() {
        jdbc.update("DELETE FROM oncall_members");
        assertThat(job.escalate(NOW)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_outbox", Long.class))
                .isZero();
    }
}
