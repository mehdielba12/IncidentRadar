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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Custom rules: validation per kind, listing with the built-in rules, update, delete or archive. */
class CustomRuleApiTest extends IntegrationTest {

    private ResultActions send(String token, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String rule(String name, String kind, String pattern, double threshold, String extra) {
        return """
                {"name": "%s", "kind": "%s", "pattern": "%s", "threshold": %s, "windowSeconds": 300,
                 "minRequests": 10, "severity": "WARNING", "enabled": true%s}
                """.formatted(name, kind, pattern, threshold, extra);
    }

    private long id(ResultActions result) throws Exception {
        return ((Number) JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }

    @Test
    void eachKindIsValidatedAndListedWithTheBuiltInRules() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        String developer = login(createUser(Role.DEVELOPER));
        long service = createService(admin, "paiements");

        send(developer, post("/api/rules/custom"), rule("OOM", "LOG_PATTERN", "OutOfMemory", 1, ""))
                .andExpect(status().isForbidden());
        send(admin, post("/api/rules/custom"), rule("OOM", "LOG_PATTERN", "", 1, ""))
                .andExpect(status().isBadRequest());
        send(admin, post("/api/rules/custom"), rule("OOM", "LOG_PATTERN", "OutOfMemory", 1.5, ""))
                .andExpect(status().isBadRequest());
        send(admin, post("/api/rules/custom"), rule("Lent", "ROUTE_LATENCY", "api/checkout", 800, ""))
                .andExpect(status().isBadRequest());
        send(admin, post("/api/rules/custom"), rule("5xx", "ROUTE_ERROR_RATE", "/api/pay", 5, ""))
                .andExpect(status().isBadRequest());
        send(
                        admin,
                        post("/api/rules/custom"),
                        rule("Lent", "ROUTE_LATENCY", "/api/checkout", 800, ", \"logLevel\": \"ERROR\""))
                .andExpect(status().isBadRequest());
        send(
                        admin,
                        post("/api/rules/custom"),
                        rule("Lent", "ROUTE_LATENCY", "/api/checkout", 800, ", \"serviceId\": 999999"))
                .andExpect(status().isNotFound());

        long oom = id(send(
                        admin,
                        post("/api/rules/custom"),
                        rule("OOM", "LOG_PATTERN", "OutOfMemory", 2, ", \"logLevel\": \"ERROR\""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("CUSTOM"))
                .andExpect(jsonPath("$.customKind").value("LOG_PATTERN"))
                .andExpect(jsonPath("$.minRequests").value(1))
                .andExpect(jsonPath("$.logLevel").value("ERROR")));
        send(admin, post("/api/rules/custom"), rule("oom", "NEW_ERROR", "", 1, ""))
                .andExpect(status().isConflict());
        send(
                        admin,
                        post("/api/rules/custom"),
                        rule("Checkout lent", "ROUTE_LATENCY", "/api/checkout", 800, ", \"serviceId\": " + service))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.serviceId").value(service))
                .andExpect(jsonPath("$.minRequests").value(10));

        mvc.perform(get("/api/rules").header(AUTHORIZATION, developer))
                .andExpect(jsonPath("$.length()").value(8))
                .andExpect(jsonPath("$[0].customKind").doesNotExist())
                .andExpect(jsonPath("$[6].name").value("OOM"));

        // Changed through its own endpoint, never its kind.
        send(admin, put("/api/rules/custom/" + oom), rule("OOM", "LOG_PATTERN", "OutOfMemoryError", 3, ""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pattern").value("OutOfMemoryError"))
                .andExpect(jsonPath("$.threshold").value(3.0));
        send(admin, put("/api/rules/custom/" + oom), rule("OOM", "NEW_ERROR", "", 3, ""))
                .andExpect(status().isBadRequest());
        send(admin, put("/api/rules/" + oom), """
                {"threshold": 1, "windowSeconds": 60, "minRequests": 1, "severity": "CRITICAL", "enabled": true}
                """).andExpect(status().isBadRequest());
    }

    @Test
    void aDeletedRuleIsArchivedWhenIncidentsReferToIt() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "paiements");
        long unused = id(send(admin, post("/api/rules/custom"), rule("Nouvelle", "NEW_ERROR", "", 1, "")));
        long used = id(send(admin, post("/api/rules/custom"), rule("OOM", "LOG_PATTERN", "OutOfMemory", 1, "")));
        jdbc.update("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at, trigger_values)
                VALUES (?, ?, 'OOM sur paiements', 'WARNING', now(), now(), '{}')
                """, service, used);

        mvc.perform(delete("/api/rules/custom/" + unused).header(AUTHORIZATION, admin))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/rules/custom/" + used).header(AUTHORIZATION, admin))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/rules").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.length()").value(6));
        // The incident keeps its rule (and its name).
        mvc.perform(get("/api/incidents").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$[0].ruleName").value("OOM"))
                .andExpect(jsonPath("$[0].ruleId").value(used))
                .andExpect(jsonPath("$[0].ruleType").value("CUSTOM"));
        // The name is free again.
        send(admin, post("/api/rules/custom"), rule("OOM", "LOG_PATTERN", "OutOfMemory", 1, ""))
                .andExpect(status().isCreated());
        mvc.perform(delete("/api/rules/custom/" + used).header(AUTHORIZATION, admin))
                .andExpect(status().isNotFound());
    }

    @Test
    void anotherOrganizationCannotTouchThem() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long oom = id(send(admin, post("/api/rules/custom"), rule("OOM", "LOG_PATTERN", "OutOfMemory", 1, "")));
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
        mvc.perform(get("/api/rules").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(6));
        send(other, put("/api/rules/custom/" + oom), rule("X", "LOG_PATTERN", "x", 1, ""))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/rules/custom/" + oom).header(AUTHORIZATION, other))
                .andExpect(status().isNotFound());
    }
}
