package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A failing catalogue makes its caller (commandes) fail too: both log errors for the same requests,
 * the catalogue first. The two incidents are grouped, with the catalogue as probable origin.
 */
class CorrelationApiTest extends IntegrationTest {

    private String viewer;
    private long catalogueIncident;
    private long commandesIncident;
    private long unrelatedIncident;

    private long incident(long serviceId, String ruleType, String startedAgo) {
        return jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       trigger_values)
                SELECT ?, id, 'Incident ' || ?, severity, now() - CAST(? AS interval), now(), '{}'
                FROM alert_rules WHERE type = ?
                RETURNING id
                """, Long.class, serviceId, serviceId, startedAgo, ruleType);
    }

    @BeforeEach
    void cascadingFailure() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long catalogue = createService(admin, "catalogue");
        long commandes = createService(admin, "commandes");
        long paiements = createService(admin, "paiements");
        String catalogueKey = createKey(admin, catalogue);
        String commandesKey = createKey(admin, commandes);

        Instant t = Instant.now().minusSeconds(90);
        var catalogueLogs = new ArrayList<String>();
        var commandesLogs = new ArrayList<String>();
        for (int i = 0; i < 10; i++) {
            String requestId = "req-" + i;
            catalogueLogs.add(event(
                    "log",
                    t.plusSeconds(i),
                    "\"level\": \"ERROR\", \"message\": \"DB timeout\"," + " \"requestId\": \"" + requestId + "\""));
            commandesLogs.add(event(
                    "log",
                    t.plusSeconds(i).plusMillis(200),
                    "\"level\": \"ERROR\", \"message\":" + " \"Catalogue unavailable\", \"requestId\": \"" + requestId
                            + "\""));
        }
        ingest(catalogueKey, catalogueLogs).andExpect(status().isAccepted());
        ingest(commandesKey, commandesLogs).andExpect(status().isAccepted());

        catalogueIncident = incident(catalogue, "HIGH_ERROR_RATE", "60 seconds");
        commandesIncident = incident(commandes, "HIGH_ERROR_RATE", "60 seconds");
        unrelatedIncident = incident(paiements, "HIGH_LATENCY", "60 seconds"); // same time, no shared request
        incident(catalogue, "HIGH_LATENCY", "2 hours"); // same service but long before
        // Same service, recent, but resolved before the others started: it cannot explain them.
        long earlier = incident(catalogue, "SILENT_SERVICE", "4 minutes");
        jdbc.update(
                "UPDATE incidents SET status = 'RESOLVED', resolved_at = now() - interval '3 minutes'"
                        + " WHERE id = ?",
                earlier);

        viewer = login(createUser(Role.VIEWER));
    }

    @Test
    void theCallerIncidentPointsToTheCalledServiceAsProbableOrigin() throws Exception {
        mvc.perform(get("/api/incidents/{id}/related", commandesIncident).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(catalogueIncident))
                .andExpect(jsonPath("$[0].serviceName").value("catalogue"))
                .andExpect(jsonPath("$[0].sharedRequests").value(10))
                .andExpect(jsonPath("$[0].probableOrigin").value(true))
                .andExpect(jsonPath("$[0].probableConsequence").value(false));
    }

    @Test
    void theOriginKnowsWhichIncidentsItProbablyCaused() throws Exception {
        mvc.perform(get("/api/incidents/{id}/related", catalogueIncident).header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(commandesIncident))
                .andExpect(jsonPath("$[0].probableConsequence").value(true));
    }

    @Test
    void incidentsWithoutSharedRequestsOrFarApartAreNotRelated() throws Exception {
        mvc.perform(get("/api/incidents/{id}/related", unrelatedIncident).header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void openIncidentsAreGroupedWithTheirProbableOrigin() throws Exception {
        mvc.perform(get("/api/incidents/groups").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].incidentIds.length()").value(2))
                .andExpect(jsonPath("$[0].originId").value(catalogueIncident));
    }

    @Test
    void unknownIncidentReturns404() throws Exception {
        mvc.perform(get("/api/incidents/999999/related").header(AUTHORIZATION, viewer))
                .andExpect(status().isNotFound());
    }
}
