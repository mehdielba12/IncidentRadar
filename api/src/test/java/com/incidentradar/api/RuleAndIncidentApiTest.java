package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class RuleAndIncidentApiTest extends IntegrationTest {

    private static final String RULE_UPDATE = """
            {"threshold": 0.1, "windowSeconds": 300, "minRequests": 50, "severity": "WARNING", "enabled": true}
            """;

    private String admin;
    private String viewer;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.update("UPDATE alert_rules SET threshold = 0.05, window_seconds = 120, min_requests = 20,"
                + " severity = 'CRITICAL', enabled = TRUE WHERE type = 'HIGH_ERROR_RATE'");
        admin = login(createUser(Role.ADMIN));
        viewer = login(createUser(Role.VIEWER));
    }

    /** Incidents are opened by the worker; here they are inserted directly. */
    private long insertIncident(long serviceId, String ruleType, String status) {
        return jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, status, severity, first_detected_at,
                                       last_detected_at, trigger_values)
                SELECT ?, id, 'Incident ' || type, ?, severity, now() - interval '5 minutes', now(),
                       '{"errorRate": 0.12}'
                FROM alert_rules WHERE type = ?
                RETURNING id
                """, Long.class, serviceId, status, ruleType);
    }

    @Test
    void everyRoleReadsTheInitialRules() throws Exception {
        mvc.perform(get("/api/rules").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[0].type").value("HIGH_ERROR_RATE"))
                .andExpect(jsonPath("$[0].threshold").value(0.05))
                .andExpect(jsonPath("$[0].minRequests").value(20))
                .andExpect(jsonPath("$[2].type").value("SILENT_SERVICE"))
                .andExpect(jsonPath("$[2].threshold").value(60.0));
    }

    @Test
    void onlyAdminsTuneRules() throws Exception {
        mvc.perform(put("/api/rules/1")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(RULE_UPDATE))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/rules/1")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(RULE_UPDATE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.threshold").value(0.1))
                .andExpect(jsonPath("$.windowSeconds").value(300))
                .andExpect(jsonPath("$.severity").value("WARNING"));
    }

    @Test
    void invalidRuleSettingsAreRejected() throws Exception {
        for (String body : new String[] {
            RULE_UPDATE.replace("0.1", "1.5"), // an error rate is a ratio
            RULE_UPDATE.replace("300", "10"), // window too short
            RULE_UPDATE.replace("\"minRequests\": 50", "\"minRequests\": 0")
        }) {
            mvc.perform(put("/api/rules/1")
                            .header(AUTHORIZATION, admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void listsIncidentsUnresolvedFirstWithTheirServiceAndRule() throws Exception {
        long serviceId = createService(admin, "catalogue");
        insertIncident(serviceId, "HIGH_LATENCY", "RESOLVED");
        long open = insertIncident(serviceId, "HIGH_ERROR_RATE", "OPEN");

        mvc.perform(get("/api/incidents").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(open))
                .andExpect(jsonPath("$[0].serviceName").value("catalogue"))
                .andExpect(jsonPath("$[0].ruleName").value("Erreurs élevées"))
                .andExpect(jsonPath("$[0].triggerValues.errorRate").value(0.12));
        mvc.perform(get("/api/incidents").param("open", "true").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void countsOpenIncidentsForNotificationsAndTheDashboard() throws Exception {
        long serviceId = createService(admin, "catalogue");
        insertIncident(serviceId, "HIGH_ERROR_RATE", "OPEN");
        insertIncident(serviceId, "HIGH_LATENCY", "IN_PROGRESS");

        mvc.perform(get("/api/incidents/open-count").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.open").value(2))
                .andExpect(jsonPath("$.critical").value(1));
        mvc.perform(get("/api/metrics/overview").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.services[0].openIncidents").value(2));
    }

    @Test
    void returnsAnIncidentWithItsHistory() throws Exception {
        long serviceId = createService(admin, "catalogue");
        long id = insertIncident(serviceId, "HIGH_ERROR_RATE", "OPEN");
        jdbc.update(
                "INSERT INTO incident_events (incident_id, type, payload) VALUES (?, 'DETECTED', '{\"errors\": 12}')",
                id);

        mvc.perform(get("/api/incidents/{id}", id).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.incident.title").value("Incident HIGH_ERROR_RATE"))
                .andExpect(jsonPath("$.events[0].type").value("DETECTED"))
                .andExpect(jsonPath("$.events[0].payload.errors").value(12));
        mvc.perform(get("/api/incidents/999").header(AUTHORIZATION, viewer)).andExpect(status().isNotFound());
    }
}
