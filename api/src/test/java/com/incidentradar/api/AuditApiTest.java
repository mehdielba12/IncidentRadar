package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** The audit log: what is recorded (and what not), who reads it, filters, isolation. */
class AuditApiTest extends IntegrationTest {

    @Test
    void successfulChangesAreRecordedWithTheirActorAndRouteNeverTheirBody() throws Exception {
        User adminUser = createUser(Role.ADMIN);
        String admin = login(adminUser);
        long service = createService(admin, "paiements");
        long rule = jdbc.queryForObject(
                "SELECT id FROM alert_rules WHERE organization_id = 1 AND type = 'HIGH_LATENCY'", Long.class);
        mvc.perform(
                        put("/api/rules/" + rule)
                                .header(AUTHORIZATION, admin)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"threshold\": 900, \"windowSeconds\": 120, \"minRequests\": 20, \"severity\": \"WARNING\", \"enabled\": true}"))
                .andExpect(status().isOk());
        // Refused: not recorded.
        mvc.perform(
                        put("/api/rules/" + rule)
                                .header(AUTHORIZATION, admin)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"threshold\": -1, \"windowSeconds\": 120, \"minRequests\": 20, \"severity\": \"WARNING\", \"enabled\": true}"))
                .andExpect(status().isBadRequest());
        // A secret in the body: never stored.
        mvc.perform(put("/api/organization/notifications")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"webhookSecret\": \"super-secret-value\", \"emails\": []}"))
                .andExpect(status().isOk());
        // Reads and ingestion: not recorded.
        mvc.perform(get("/api/rules").header(AUTHORIZATION, admin)).andExpect(status().isOk());
        ingest(createKey(admin, service), List.of(event("heartbeat", Instant.now(), "")))
                .andExpect(status().isAccepted());

        mvc.perform(get("/api/audit").header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items[0].route").value("/api/services/{id}/keys"))
                .andExpect(jsonPath("$.items[0].pathVariables.id").value(String.valueOf(service)))
                .andExpect(jsonPath("$.items[1].route").value("/api/organization/notifications"))
                .andExpect(jsonPath("$.items[2].method").value("PUT"))
                .andExpect(jsonPath("$.items[2].route").value("/api/rules/{id}"))
                .andExpect(jsonPath("$.items[2].actorName").value(adminUser.getFullName()))
                .andExpect(jsonPath("$.items[3].route").value("/api/services"))
                .andExpect(jsonPath("$.actors.length()").value(1));
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM audit_log WHERE CAST(path_variables AS TEXT) LIKE '%secret%'",
                        Long.class))
                .isZero();

        mvc.perform(get("/api/audit").param("resource", "rules").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/audit")
                        .param("actor", "USER:" + adminUser.getId())
                        .param("size", "2")
                        .header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void onlyAdministratorsReadItAndOnlyTheirOrganizations() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        createService(admin, "paiements");
        mvc.perform(get("/api/audit").header(AUTHORIZATION, login(createUser(Role.DEVELOPER))))
                .andExpect(status().isForbidden());

        String body = mvc.perform(post("/api/auth/signup")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "Other", "fullName": "O", "email": "o@other.test", "password": "%s"}
                                """.formatted(PASSWORD)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String other = "Bearer " + JsonPath.read(body, "$.accessToken");
        mvc.perform(get("/api/audit").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.total").value(0));
    }
}
