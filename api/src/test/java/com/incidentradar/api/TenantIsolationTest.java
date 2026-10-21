package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Multi-tenancy: an organization created by sign-up sees none of the default organization's data, and every
 * id of another organization answers 404, as if it did not exist.
 */
class TenantIsolationTest extends IntegrationTest {

    private String adminA;
    private long serviceA;
    private long incidentA;
    private long logA;
    private long ruleA;
    private long userA;
    private String adminB;

    @BeforeEach
    void twoOrganizations() throws Exception {
        var admin = createUser(Role.ADMIN);
        userA = admin.getId();
        adminA = login(admin);
        serviceA = createService(adminA, "catalogue");
        String key = createKey(adminA, serviceA);
        Instant now = Instant.now();
        ingest(
                        key,
                        List.of(
                                event("log", now, "\"level\": \"ERROR\", \"message\": \"boom\", \"requestId\": \"r1\""),
                                event(
                                        "request",
                                        now,
                                        "\"route\": \"/api/products\", \"status\": 500, \"durationMs\": 12"),
                                event("deployment", now, "\"version\": \"1.0.0\"")))
                .andExpect(status().isAccepted());
        logA = jdbc.queryForObject("SELECT id FROM log_events", Long.class);
        ruleA = jdbc.queryForObject(
                "SELECT id FROM alert_rules WHERE organization_id = 1 AND type = 'HIGH_ERROR_RATE'", Long.class);
        incidentA = jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       trigger_values)
                VALUES (?, ?, 'Erreurs sur catalogue', 'CRITICAL', now() - interval '2 minutes', now(), '{}')
                RETURNING id
                """, Long.class, serviceA, ruleA);
        jdbc.update("INSERT INTO slos (service_id, objective) VALUES (?, 0.99)", serviceA);

        adminB = signup("Acme", "owner@acme.test");
    }

    private String signup(String organization, String email) throws Exception {
        String body = mvc.perform(post("/api/auth/signup")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "%s", "fullName": "Owner", "email": "%s", "password": "%s"}
                                """.formatted(organization, email, PASSWORD)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    private MockHttpServletRequestBuilder as(String token, MockHttpServletRequestBuilder request) {
        return request.header(AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON);
    }

    @Test
    void signUpCreatesAnOrganizationWithItsAdministratorAndRules() throws Exception {
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, adminB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("owner@acme.test"))
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.organization.name").value("Acme"));
        mvc.perform(get("/api/rules").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[?(@.id == %d)]".formatted(ruleA)).isEmpty());
        mvc.perform(get("/api/auth/options"))
                .andExpect(jsonPath("$.signupEnabled").value(true));
    }

    @Test
    void signUpRefusesATakenEmailAndCrossSiteRequests() throws Exception {
        mvc.perform(post("/api/auth/signup")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "Other", "fullName": "X", "email": "OWNER@acme.test", "password": "%s"}
                                """.formatted(PASSWORD)))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "Other", "fullName": "X", "email": "x@other.test", "password": "%s"}
                                """.formatted(PASSWORD)))
                .andExpect(status().isForbidden());
        // Nothing was created by the refused attempts.
        mvc.perform(get("/api/users").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void listsShowOnlyTheOrganizationsOwnData() throws Exception {
        mvc.perform(get("/api/services").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/incidents").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/incidents/open-count").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.open").value(0));
        mvc.perform(get("/api/incidents/groups").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/logs").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/logs?requestId=r1").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/metrics/overview").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.services.length()").value(0));
        mvc.perform(get("/api/metrics/overview?from=" + Instant.now().minusSeconds(86_400))
                        .header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.services.length()").value(0));
        mvc.perform(get("/api/deployments").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/slos").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/topology").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/users").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].email").value("owner@acme.test"));
        mvc.perform(get("/api/incidents/assignees").header(AUTHORIZATION, adminB))
                .andExpect(jsonPath("$.length()").value(1));

        // The default organization still sees its own data.
        mvc.perform(get("/api/services").header(AUTHORIZATION, adminA))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/logs").header(AUTHORIZATION, adminA))
                .andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void anotherOrganizationsIdsAnswerNotFound() throws Exception {
        for (String path : List.of(
                "/api/incidents/" + incidentA,
                "/api/incidents/" + incidentA + "/timeline",
                "/api/incidents/" + incidentA + "/replay",
                "/api/incidents/" + incidentA + "/impact",
                "/api/incidents/" + incidentA + "/related",
                "/api/logs/" + logA,
                "/api/metrics/timeseries?serviceId=" + serviceA,
                "/api/services/" + serviceA + "/keys",
                "/api/slos/" + serviceA + "/budget")) {
            mvc.perform(get(path).header(AUTHORIZATION, adminB)).andExpect(status().isNotFound());
        }
        mvc.perform(as(adminB, post("/api/incidents/{id}/assign", incidentA)).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(adminB, post("/api/incidents/{id}/comments", incidentA)).content("{\"text\": \"hi\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(adminB, post("/api/incidents/{id}/status", incidentA)).content("{\"status\": \"RESOLVED\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(adminB, patch("/api/services/{id}", serviceA)).content("{\"active\": false}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(adminB, post("/api/services/{id}/keys", serviceA))).andExpect(status().isNotFound());
        mvc.perform(as(adminB, put("/api/rules/{id}", ruleA)).content("""
                                {"threshold": 0.5, "windowSeconds": 60, "minRequests": 1, "severity": "WARNING", "enabled": false}
                                """)).andExpect(status().isNotFound());
        mvc.perform(as(adminB, patch("/api/users/{id}", userA)).content("{\"active\": false}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(adminB, put("/api/slos/{id}", serviceA)).content("{\"objective\": 0.9, \"windowDays\": 7}"))
                .andExpect(status().isNotFound());

        // Untouched.
        mvc.perform(get("/api/incidents/{id}", incidentA).header(AUTHORIZATION, adminA))
                .andExpect(jsonPath("$.incident.status").value("OPEN"))
                .andExpect(jsonPath("$.events.length()").value(0));
        mvc.perform(get("/api/services").header(AUTHORIZATION, adminA))
                .andExpect(jsonPath("$[0].active").value(true));
    }

    @Test
    void anIncidentCannotBeAssignedToSomeoneOfAnotherOrganization() throws Exception {
        long ownerB = users.findByEmail("owner@acme.test").orElseThrow().getId();
        mvc.perform(as(adminA, post("/api/incidents/{id}/assign", incidentA))
                        .content("{\"assigneeId\": %d}".formatted(ownerB)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void serviceNamesAreUniquePerOrganizationOnly() throws Exception {
        createService(adminB, "catalogue");
        mvc.perform(as(adminB, post("/api/services"))
                        .content("{\"name\": \"catalogue\", \"environment\": \"PRODUCTION\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void notificationSettingsBelongToTheOrganizationAndHideTheSecret() throws Exception {
        mvc.perform(as(adminB, put("/api/organization/notifications")).content("""
                                {"webhookUrl": "https://hooks.example.com/abc", "webhookSecret": "s3cret",
                                 "emails": ["Ops@Acme.test", "ops@acme.test"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.webhookUrl").value("https://hooks.example.com/abc"))
                .andExpect(jsonPath("$.webhookSecretSet").value(true))
                .andExpect(jsonPath("$.webhookSecret").doesNotExist())
                .andExpect(jsonPath("$.emails.length()").value(1));
        mvc.perform(get("/api/organization/notifications").header(AUTHORIZATION, adminA))
                .andExpect(jsonPath("$.webhookUrl").doesNotExist());
        mvc.perform(as(adminB, put("/api/organization/notifications")).content("{\"webhookUrl\": \"ftp://x\"}"))
                .andExpect(status().isBadRequest());

        String viewerA = login(createUser(Role.VIEWER));
        mvc.perform(get("/api/organization/notifications").header(AUTHORIZATION, viewerA))
                .andExpect(status().isForbidden());
    }
}
