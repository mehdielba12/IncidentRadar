package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** Uptime checks: management, isolation between organizations, state and availability from the results. */
class UptimeApiTest extends IntegrationTest {

    private ResultActions send(
            String token,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            String body)
            throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String check(long serviceId, String name, String url) {
        return """
                {"serviceId": %d, "name": "%s", "url": "%s", "intervalSeconds": 60}
                """.formatted(serviceId, name, url);
    }

    private void result(long checkId, String ago, boolean ok, Integer status, Integer latency) {
        jdbc.update(
                "INSERT INTO uptime_results (check_id, ts, ok, status_code, latency_ms, error)"
                        + " VALUES (?, now() - CAST(? AS interval), ?, ?, ?, ?)",
                checkId,
                ago,
                ok,
                status,
                latency,
                ok ? null : "HTTP " + status);
    }

    @Test
    void checksAreManagedByDevelopersAndAdministratorsAndSummarised() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        String viewer = login(createUser(Role.VIEWER));
        long service = createService(admin, "boutique");

        send(viewer, post("/api/uptime"), check(service, "accueil", "https://boutique.example/"))
                .andExpect(status().isForbidden());
        send(admin, post("/api/uptime"), check(service, "accueil", "ftp://boutique.example/"))
                .andExpect(status().isBadRequest());
        send(admin, post("/api/uptime"), check(service, "accueil", "https://user:pw@boutique.example/"))
                .andExpect(status().isBadRequest());
        send(admin, post("/api/uptime"), check(999_999, "accueil", "https://boutique.example/"))
                .andExpect(status().isNotFound());
        send(admin, post("/api/uptime"), """
                {"serviceId": %d, "name": "tête", "url": "https://boutique.example/", "method": "HEAD", "keyword": "ok"}
                """.formatted(service)).andExpect(status().isBadRequest());

        String created = send(admin, post("/api/uptime"), check(service, "accueil", "https://boutique.example/"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.state").value("PENDING"))
                .andExpect(jsonPath("$.serviceName").value("boutique"))
                .andExpect(jsonPath("$.method").value("GET"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        long id = ((Number) JsonPath.read(created, "$.id")).longValue();
        send(admin, post("/api/uptime"), check(service, "accueil", "https://boutique.example/"))
                .andExpect(status().isConflict());

        // 3 successes then 1 failure: down now, 75 % over 24 h.
        result(id, "40 minutes", true, 200, 100);
        result(id, "30 minutes", true, 200, 200);
        result(id, "20 minutes", true, 200, 300);
        result(id, "10 minutes", false, 503, 50);
        mvc.perform(get("/api/uptime").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].state").value("DOWN"))
                .andExpect(jsonPath("$[0].last.statusCode").value(503))
                .andExpect(jsonPath("$[0].availability24h").value(0.75))
                .andExpect(jsonPath("$[0].averageLatency24h").value(200.0))
                .andExpect(jsonPath("$[0].downSince").exists())
                .andExpect(jsonPath("$[0].recent.length()").value(4))
                .andExpect(jsonPath("$[0].recent[0].latencyMs").value(100));
        mvc.perform(get("/api/uptime/" + id + "/history").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bucketMinutes").value(5))
                .andExpect(jsonPath("$.failures.length()").value(1))
                .andExpect(jsonPath("$.failures[0].error").value("HTTP 503"));

        send(admin, put("/api/uptime/" + id), """
                {"serviceId": %d, "name": "accueil", "url": "https://boutique.example/", "enabled": false}
                """.formatted(service))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("PAUSED"));
        mvc.perform(delete("/api/uptime/" + id).header(AUTHORIZATION, admin)).andExpect(status().isNoContent());
        mvc.perform(get("/api/uptime/" + id).header(AUTHORIZATION, admin)).andExpect(status().isNotFound());
    }

    @Test
    void anotherOrganizationNeitherSeesNorTargetsTheChecks() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "boutique");
        String created = send(admin, post("/api/uptime"), check(service, "accueil", "https://boutique.example/"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        long id = ((Number) JsonPath.read(created, "$.id")).longValue();

        String other = "Bearer "
                + JsonPath.read(
                        mvc.perform(post("/api/auth/signup")
                                        .header("X-Requested-With", "IncidentRadar")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("""
                                                {"organizationName": "Other", "fullName": "O", "email": "o@other.test", "password": "%s"}
                                                """.formatted(PASSWORD)))
                                .andReturn()
                                .getResponse()
                                .getContentAsString(),
                        "$.accessToken");
        mvc.perform(get("/api/uptime").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/uptime/" + id).header(AUTHORIZATION, other)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/uptime/" + id).header(AUTHORIZATION, other)).andExpect(status().isNotFound());
        // Nor attaches a check to a service of the first organization.
        send(other, post("/api/uptime"), check(service, "pirate", "https://boutique.example/"))
                .andExpect(status().isNotFound());
    }

    @Test
    void theUptimeRuleIsTunedInWholeFailures() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long rule = jdbc.queryForObject(
                "SELECT id FROM alert_rules WHERE organization_id = 1 AND type = 'UPTIME'", Long.class);
        String body = """
                {"threshold": %s, "windowSeconds": 60, "minRequests": 1, "severity": "CRITICAL", "enabled": true}
                """;
        send(admin, put("/api/rules/" + rule), body.formatted("2.5")).andExpect(status().isBadRequest());
        send(admin, put("/api/rules/" + rule), body.formatted("11")).andExpect(status().isBadRequest());
        send(admin, put("/api/rules/" + rule), body.formatted("5")).andExpect(status().isOk());
    }
}
