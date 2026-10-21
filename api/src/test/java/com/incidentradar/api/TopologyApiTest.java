package com.incidentradar.api;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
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
 * Commandes calls catalogue for each order: both measure the same request ids, the commandes request
 * enclosing the catalogue one. The service map shows commandes → catalogue, with the calls that failed.
 */
class TopologyApiTest extends IntegrationTest {

    private String viewer;
    private long catalogue;
    private long commandes;
    private long paiements;
    private long incident;

    /** A request measured by a service: timestamp = end of the request, as client-spring sends it. */
    private static String request(Instant end, int status, int durationMs, String requestId) {
        return event(
                "request",
                end,
                "\"route\": \"/api/x\", \"status\": " + status + ", \"durationMs\": " + durationMs
                        + (requestId == null ? "" : ", \"requestId\": \"" + requestId + "\""));
    }

    @BeforeEach
    void commandesCallsCatalogue() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        catalogue = createService(admin, "catalogue");
        commandes = createService(admin, "commandes");
        paiements = createService(admin, "paiements");

        Instant t = Instant.now().minusSeconds(300);
        var catalogueEvents = new ArrayList<String>();
        var commandesEvents = new ArrayList<String>();
        var paiementsEvents = new ArrayList<String>();
        for (int i = 0; i < 10; i++) {
            String id = "order-" + i;
            Instant start = t.plusSeconds(i * 10L);
            // Catalogue answers in 30 ms, 10 ms after commandes started; commandes ends 20 ms later.
            boolean failed = i < 4;
            catalogueEvents.add(request(start.plusMillis(40), failed ? 503 : 200, 30, id));
            commandesEvents.add(request(start.plusMillis(60), failed ? 502 : 201, 60, id));
            // Paiements handles unrelated requests at the same time.
            paiementsEvents.add(request(start.plusMillis(50), 200, 20, "pay-" + i));
        }
        catalogueEvents.add(event("heartbeat", t, ""));
        ingest(createKey(admin, catalogue), catalogueEvents).andExpect(status().isAccepted());
        ingest(createKey(admin, commandes), commandesEvents).andExpect(status().isAccepted());
        ingest(createKey(admin, paiements), paiementsEvents).andExpect(status().isAccepted());

        incident = jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       trigger_values)
                SELECT ?, id, 'Erreurs catalogue', severity, now() - interval '4 minutes', now() - interval '3 minutes', '{}'
                FROM alert_rules WHERE type = 'HIGH_ERROR_RATE'
                RETURNING id
                """, Long.class, catalogue);

        viewer = login(createUser(Role.VIEWER));
    }

    @Test
    void theCallerAndTheCalledServiceAreDiscoveredFromSharedRequestIds() throws Exception {
        mvc.perform(get("/api/topology").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].callerId").value(commandes))
                .andExpect(jsonPath("$[0].calleeId").value(catalogue))
                .andExpect(jsonPath("$[0].calls").value(10))
                .andExpect(jsonPath("$[0].failedCalls").value(4));
    }

    @Test
    void aPeriodLongerThanADayIsRejected() throws Exception {
        Instant now = Instant.now();
        mvc.perform(get("/api/topology")
                        .param("from", now.minusSeconds(2 * 86_400).toString())
                        .param("to", now.toString())
                        .header(AUTHORIZATION, viewer))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theTopologyRequiresAUser() throws Exception {
        mvc.perform(get("/api/topology")).andExpect(status().isUnauthorized());
    }

    @Test
    void theReplayGivesEveryServiceForEveryMinuteAroundTheIncident() throws Exception {
        mvc.perform(get("/api/incidents/{id}/replay", incident).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                // Paiements, active at the same time but linked to neither, stays out of the replay.
                .andExpect(jsonPath("$.services", hasSize(2)))
                .andExpect(jsonPath(
                        "$.services[*].name", org.hamcrest.Matchers.containsInAnyOrder("catalogue", "commandes")))
                .andExpect(jsonPath("$.edges[0].callerId").value(commandes))
                // From 15 min before the first detection to now (the margin after it is still to come).
                .andExpect(jsonPath("$.frames", hasSize(greaterThan(18))))
                .andExpect(jsonPath("$.frames[*].services", everyItem(hasSize(2))))
                .andExpect(jsonPath("$.frames[*].services[*].errors", hasItem(greaterThan(0))))
                .andExpect(jsonPath("$.incidents[0].id").value(incident))
                .andExpect(jsonPath("$.incidents[0].serviceId").value(catalogue));
    }

    @Test
    void anUnknownIncidentHasNoReplay() throws Exception {
        mvc.perform(get("/api/incidents/999999/replay").header(AUTHORIZATION, viewer))
                .andExpect(status().isNotFound());
    }
}
