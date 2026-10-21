package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** Acceptance criteria 06 (a viewer cannot modify an incident), 07 (assign, comment, resolve) and 08 (timeline). */
class IncidentWorkflowTest extends IntegrationTest {

    private String developer;
    private User developerUser;
    private String viewer;
    private long serviceId;
    private long incidentId;
    private String key;

    @BeforeEach
    void openIncident() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        developerUser = createUser(Role.DEVELOPER);
        developer = login(developerUser);
        viewer = login(createUser(Role.VIEWER));
        serviceId = createService(admin, "catalogue");
        key = createKey(admin, serviceId);
        incidentId = jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       trigger_values)
                SELECT ?, id, 'Taux d''erreurs 5xx élevé sur catalogue', 'CRITICAL', now() - interval '2 minutes',
                       now(), '{"errorRate": 0.3}'
                FROM alert_rules WHERE type = 'HIGH_ERROR_RATE'
                RETURNING id
                """, Long.class, serviceId);
        jdbc.update("INSERT INTO incident_events (incident_id, type) VALUES (?, 'DETECTED')", incidentId);
    }

    private ResultActions act(String token, String action, String json) throws Exception {
        return mvc.perform(post("/api/incidents/{id}/" + action, incidentId)
                .header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    @Test
    void aViewerCannotModifyAnIncident() throws Exception {
        act(viewer, "assign", "{}").andExpect(status().isForbidden());
        act(viewer, "comments", "{\"text\": \"hi\"}").andExpect(status().isForbidden());
        act(viewer, "status", "{\"status\": \"RESOLVED\"}").andExpect(status().isForbidden());
        mvc.perform(get("/api/incidents/{id}", incidentId).header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.incident.status").value("OPEN"))
                .andExpect(jsonPath("$.events.length()").value(1));
    }

    @Test
    void takingAnIncidentAssignsItAndStartsWork() throws Exception {
        act(developer, "assign", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.incident.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.incident.assigneeName").value("DEVELOPER"))
                .andExpect(jsonPath("$.events[1].type").value("ASSIGNED"))
                .andExpect(jsonPath("$.events[1].authorName").value("DEVELOPER"))
                .andExpect(jsonPath("$.events[1].payload.assigneeId").value(developerUser.getId()))
                .andExpect(jsonPath("$.events[2].type").value("STATUS_CHANGED"))
                .andExpect(jsonPath("$.events[2].payload.to").value("IN_PROGRESS"));
    }

    @Test
    void anIncidentCanOnlyBeAssignedToADeveloperOrAdmin() throws Exception {
        long viewerId = users.findByEmail("viewer@example.com").orElseThrow().getId();

        act(developer, "assign", "{\"assigneeId\": %d}".formatted(viewerId)).andExpect(status().isBadRequest());
    }

    @Test
    void commentsAreStoredVerbatimWithTheirAuthor() throws Exception {
        String text = "Rollback v1.4 \\\"quoted\\\" <b>not html</b> ' ; DROP TABLE users; --";

        act(developer, "comments", "{\"text\": \"%s\"}".formatted(text))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events[1].type").value("COMMENTED"))
                .andExpect(jsonPath("$.events[1].payload.text")
                        .value("Rollback v1.4 \"quoted\" <b>not html</b> ' ; DROP TABLE users; --"));
        act(developer, "comments", "{\"text\": \"  \"}").andExpect(status().isBadRequest());
    }

    @Test
    void resolvingRecordsWhoAndWhenAndCannotBeUndone() throws Exception {
        act(developer, "status", "{\"status\": \"RESOLVED\", \"comment\": \"Fixed by rollback\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.incident.status").value("RESOLVED"))
                .andExpect(jsonPath("$.incident.resolvedAt").isNotEmpty())
                .andExpect(jsonPath("$.events[1].payload.text").value("Fixed by rollback"))
                .andExpect(jsonPath("$.events[2].payload.from").value("OPEN"))
                .andExpect(jsonPath("$.events[2].payload.to").value("RESOLVED"));

        assertThat(jdbc.queryForObject("SELECT resolved_by FROM incidents WHERE id = ?", Long.class, incidentId))
                .isEqualTo(developerUser.getId());
        assertThat(jdbc.queryForList(
                        "SELECT kind FROM notification_outbox WHERE incident_id = ?", String.class, incidentId))
                .containsExactly("RESOLVED"); // queued in the same transaction, delivered by the worker
        act(developer, "status", "{\"status\": \"IN_PROGRESS\"}").andExpect(status().isConflict());
        act(developer, "assign", "{}").andExpect(status().isConflict());
        // Post-mortem notes remain possible.
        act(developer, "comments", "{\"text\": \"Root cause: pool exhausted\"}").andExpect(status().isOk());
    }

    @Test
    void unknownIncidentReturns404() throws Exception {
        mvc.perform(post("/api/incidents/999/assign")
                        .header(AUTHORIZATION, developer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/incidents/999/timeline").header(AUTHORIZATION, viewer))
                .andExpect(status().isNotFound());
    }

    @Test
    void timelineGathersDeploymentsMetricsErrorLogsAndHistory() throws Exception {
        Instant now = Instant.now();
        ingest(
                        key,
                        List.of(
                                event("deployment", now.minusSeconds(630), "\"version\": \"1.4.0\""),
                                event(
                                        "deployment",
                                        now.minusSeconds(7200),
                                        "\"version\": \"1.3.0\""), // outside the window
                                event(
                                        "request",
                                        now.minusSeconds(90),
                                        "\"route\": \"/api/products\", \"status\": 500, \"durationMs\": 80"),
                                event(
                                        "log",
                                        now.minusSeconds(90),
                                        "\"level\": \"ERROR\", \"message\": \"Pool exhausted\""),
                                event(
                                        "log",
                                        now.minusSeconds(90),
                                        "\"level\": \"INFO\", \"message\": \"Order created\"")))
                .andExpect(status().isAccepted());
        act(developer, "comments", "{\"text\": \"Looking at the 1.4.0 deployment\"}")
                .andExpect(status().isOk());

        mvc.perform(get("/api/incidents/{id}/timeline", incidentId).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.detail.incident.id").value(incidentId))
                .andExpect(jsonPath("$.deployments.length()").value(1))
                .andExpect(jsonPath("$.deployments[0].deployment.version").value("1.4.0"))
                .andExpect(jsonPath("$.deployments[0].minutesBeforeDetection").value(8))
                .andExpect(jsonPath("$.logs.length()").value(1))
                .andExpect(jsonPath("$.logs[0].message").value("Pool exhausted"))
                .andExpect(jsonPath("$.logsTruncated").value(false))
                .andExpect(jsonPath("$.metrics.buckets").isNotEmpty())
                .andExpect(jsonPath("$.detail.events[1].payload.text").value("Looking at the 1.4.0 deployment"));
    }

    @Test
    void assigneesAreActiveDevelopersAndAdmins() throws Exception {
        mvc.perform(get("/api/incidents/assignees").header(AUTHORIZATION, developer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/incidents/assignees").header(AUTHORIZATION, viewer))
                .andExpect(status().isForbidden());
    }
}
