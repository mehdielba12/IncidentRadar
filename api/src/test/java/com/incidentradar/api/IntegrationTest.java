package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.organization.Organization;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.incidentradar.common.user.UserRepository;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Base class: full application context, real PostgreSQL, empty tables before each test. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

    protected static final String PASSWORD = "correct-horse-battery";
    protected static final String AUTHORIZATION = HttpHeaders.AUTHORIZATION;

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected UserRepository users;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void cleanDatabase() {
        jdbc.execute(
                "TRUNCATE dashboards, api_keys, audit_log, metric_points, metric_definitions, weekly_reports, demo_runs, slos, request_minutes, rate_limit_buckets, notification_outbox, incident_events, incidents, users, services, ingestion_keys, log_events,"
                        + " request_metrics, heartbeats, deployments RESTART IDENTITY CASCADE");
        // Organizations created by sign-up tests; the default one (migration V11) stays.
        jdbc.execute("DELETE FROM alert_rules WHERE organization_id <> 1 OR type = 'CUSTOM'");
        jdbc.execute("DELETE FROM organizations WHERE id <> 1");
        jdbc.execute(
                "UPDATE organizations SET name = 'IncidentRadar', webhook_url = NULL, webhook_secret = NULL, notify_emails = NULL,"
                        + " sso_domain = NULL, status_page_enabled = FALSE, status_page_slug = NULL, slack_signing_secret = NULL,"
                        + " escalation_enabled = FALSE, escalation_minutes = 15, oncall_rotation_days = 7, weekly_report_enabled = TRUE");
        jdbc.execute("UPDATE alert_rules SET runbook = ''");
    }

    protected User createUser(Role role) {
        return createUser(role, role.name().toLowerCase() + "@example.com", true);
    }

    protected User createUser(Role role, String email, boolean active) {
        var user = new User(Organization.DEFAULT_ID, email, role.name(), passwordEncoder.encode(PASSWORD), role);
        user.setActive(active);
        return users.save(user);
    }

    /** Logs in and returns the value of the Authorization header to send. */
    protected String login(User user) throws Exception {
        String body = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(user.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    /** Creates a service through the API and returns its id. */
    protected long createService(String adminToken, String name) throws Exception {
        String body = mvc.perform(post("/api/services")
                        .header(AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"%s\", \"environment\": \"PRODUCTION\"}".formatted(name)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    /** Creates an ingestion key through the API and returns its full value. */
    protected String createKey(String adminToken, long serviceId) throws Exception {
        String body = mvc.perform(post("/api/services/{id}/keys", serviceId).header(AUTHORIZATION, adminToken))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.key");
    }

    /** Sends a batch of events (JSON objects, without the envelope) with the given ingestion key. */
    protected ResultActions ingest(String key, List<String> events) throws Exception {
        var request = post("/api/ingest/batch")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"events\": [" + String.join(",", events) + "]}");
        if (key != null) {
            request.header("X-Ingestion-Key", key);
        }
        return mvc.perform(request);
    }

    /** One event as JSON; {@code fields} is the type-specific part, e.g. {@code "level": "ERROR", ...}. */
    protected static String event(String type, Instant timestamp, String fields) {
        return """
                {"type": "%s", "eventId": "%s", "timestamp": "%s"%s}
                """.formatted(type, UUID.randomUUID(), timestamp, fields.isEmpty() ? "" : ", " + fields);
    }

    protected static String credentials(String email, String password) {
        return """
                {"email": "%s", "password": "%s"}
                """.formatted(email, password);
    }
}
