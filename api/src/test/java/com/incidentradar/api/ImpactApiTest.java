package com.incidentradar.api;

import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The catalogue fails 10 requests out of 40 during its incident; commandes, which calls it, fails the
 * same 10 and has its own correlated incident. The post-mortem impact counts both, and not the requests
 * measured long before the incident.
 */
class ImpactApiTest extends IntegrationTest {

    private String viewer;
    private long catalogueIncident;
    private long resolvedIncident;

    @BeforeEach
    void cascadingFailure() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long catalogue = createService(admin, "catalogue");
        long commandes = createService(admin, "commandes");

        Instant t = Instant.now().minusSeconds(100);
        var catalogueEvents = new ArrayList<String>();
        var commandesEvents = new ArrayList<String>();
        for (int i = 0; i < 40; i++) {
            boolean failed = i < 10;
            String id = "req-" + i;
            Instant at = t.plusSeconds(i);
            catalogueEvents.add(event(
                    "request",
                    at,
                    "\"route\": \"/api/products\", \"status\": " + (failed ? 500 : 200) + ", \"durationMs\": "
                            + (failed ? 900 : 40)));
            commandesEvents.add(event(
                    "request",
                    at.plusMillis(100),
                    "\"route\": \"/api/orders\", \"status\": " + (failed ? 502 : 201) + ", \"durationMs\": 60"));
            if (failed) {
                catalogueEvents.add(event(
                        "log", at, "\"level\": \"ERROR\", \"message\": \"DB timeout\", \"requestId\": \"" + id + "\""));
                commandesEvents.add(event(
                        "log",
                        at.plusMillis(100),
                        "\"level\": \"ERROR\", \"message\": \"Catalogue down\", \"requestId\": \"" + id + "\""));
            }
        }
        // Long before the incident: not part of its impact.
        catalogueEvents.add(event(
                "request",
                Instant.now().minusSeconds(3 * 3600),
                "\"route\": \"/api/products\", \"status\": 500, \"durationMs\": 5000"));
        ingest(createKey(admin, catalogue), catalogueEvents).andExpect(status().isAccepted());
        ingest(createKey(admin, commandes), commandesEvents).andExpect(status().isAccepted());

        // HIGH_ERROR_RATE windows are 2 minutes: the impact starts 2 minutes before the first detection.
        catalogueIncident = incident(catalogue, "HIGH_ERROR_RATE", "30 seconds");
        incident(commandes, "HIGH_ERROR_RATE", "28 seconds");
        resolvedIncident = incident(catalogue, "HIGH_LATENCY", "30 seconds");
        jdbc.update(
                "UPDATE incidents SET status = 'RESOLVED', resolved_at = first_detected_at + interval '5 minutes'"
                        + " WHERE id = ?",
                resolvedIncident);

        viewer = login(createUser(Role.VIEWER));
    }

    private long incident(long serviceId, String ruleType, String detectedAgo) {
        return jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       trigger_values)
                SELECT ?, id, 'Incident', severity, now() - CAST(? AS interval), now(), '{}'
                FROM alert_rules WHERE type = ?
                RETURNING id
                """, Long.class, serviceId, detectedAgo, ruleType);
    }

    @Test
    void countsTheFailedRequestsOfTheServiceAndOfTheCorrelatedOnes() throws Exception {
        mvc.perform(get("/api/incidents/{id}/impact", catalogueIncident).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ongoing").value(true))
                .andExpect(jsonPath("$.services", hasSize(2)))
                .andExpect(jsonPath("$.services[0].serviceName").value("catalogue"))
                .andExpect(jsonPath("$.services[0].incidentService").value(true))
                .andExpect(jsonPath("$.services[0].requests").value(40))
                .andExpect(jsonPath("$.services[0].failedRequests").value(10))
                .andExpect(jsonPath("$.services[0].errorRate").value(closeTo(0.25, 0.001)))
                .andExpect(jsonPath("$.services[1].serviceName").value("commandes"))
                .andExpect(jsonPath("$.services[1].failedRequests").value(10));
    }

    @Test
    void aResolvedIncidentEndsAtItsResolution() throws Exception {
        mvc.perform(get("/api/incidents/{id}/impact", resolvedIncident).header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.ongoing").value(false))
                // 2-minute rule window before the first detection + 5 minutes until the resolution.
                .andExpect(jsonPath("$.durationSeconds").value(420));
    }

    @Test
    void anUnknownIncidentHasNoImpact() throws Exception {
        mvc.perform(get("/api/incidents/999999/impact").header(AUTHORIZATION, viewer))
                .andExpect(status().isNotFound());
    }
}
