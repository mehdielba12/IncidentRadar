package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** API keys: creation, scopes, no administration, revocation, audit, isolation. */
class ApiKeyApiTest extends IntegrationTest {

    private User adminUser;
    private String admin;
    private long service;

    @BeforeEach
    void admin() throws Exception {
        adminUser = createUser(Role.ADMIN);
        admin = login(adminUser);
        service = createService(admin, "paiements");
    }

    private String create(String scope) throws Exception {
        String body = mvc.perform(post("/api/api-keys")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"CI " + scope + "\", \"scope\": \"" + scope + "\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String key = JsonPath.read(body, "$.key");
        assertThat(key).startsWith("irk_");
        return "Bearer " + key;
    }

    private static String silence(long serviceId) {
        return "{\"serviceId\": " + serviceId + ", \"durationMinutes\": 30, \"reason\": \"Déploiement CI\"}";
    }

    @Test
    void aWriteKeyActsAsADeveloperAndIsAudited() throws Exception {
        String key = create("WRITE");
        mvc.perform(get("/api/incidents").header(AUTHORIZATION, key)).andExpect(status().isOk());
        mvc.perform(post("/api/silences")
                        .header(AUTHORIZATION, key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(silence(service)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.createdBy").value(adminUser.getFullName()));
        // No administration with a key, even one created by an administrator.
        mvc.perform(get("/api/api-keys").header(AUTHORIZATION, key)).andExpect(status().isForbidden());
        mvc.perform(post("/api/services")
                        .header(AUTHORIZATION, key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                "{\"name\": \"nouveau-service\", \"environment\": \"STAGING\", \"description\": \"\"}"))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/audit").param("resource", "silences").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.items[0].actorKind").value("API_KEY"))
                .andExpect(jsonPath("$.items[0].actorName").value("CI WRITE"));
        mvc.perform(get("/api/api-keys").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$[0].lastUsedAt").exists())
                .andExpect(jsonPath("$[0].prefix").exists())
                .andExpect(jsonPath("$[0].createdBy").value(adminUser.getFullName()));
    }

    @Test
    void aReadKeyOnlyReads() throws Exception {
        String key = create("READ");
        mvc.perform(get("/api/services").header(AUTHORIZATION, key)).andExpect(status().isOk());
        mvc.perform(post("/api/silences")
                        .header(AUTHORIZATION, key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(silence(service)))
                .andExpect(status().isForbidden());
    }

    @Test
    void wrongRevokedOrOrphanKeysAreRefused() throws Exception {
        String key = create("WRITE");
        mvc.perform(get("/api/incidents").header(AUTHORIZATION, key + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/incidents").header(AUTHORIZATION, "Bearer irk_nope_nope"))
                .andExpect(status().isUnauthorized());

        long id = jdbc.queryForObject("SELECT id FROM api_keys", Long.class);
        mvc.perform(delete("/api/api-keys/" + id).header(AUTHORIZATION, admin)).andExpect(status().isNoContent());
        mvc.perform(get("/api/incidents").header(AUTHORIZATION, key)).andExpect(status().isUnauthorized());

        // The creator deactivated: the key stops working.
        String other = create("READ");
        jdbc.update("UPDATE users SET active = FALSE WHERE id = ?", adminUser.getId());
        mvc.perform(get("/api/incidents").header(AUTHORIZATION, other)).andExpect(status().isUnauthorized());
    }

    @Test
    void anotherOrganizationCannotRevokeOrSeeThem() throws Exception {
        create("READ");
        long id = jdbc.queryForObject("SELECT id FROM api_keys", Long.class);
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
        mvc.perform(get("/api/api-keys").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(delete("/api/api-keys/" + id).header(AUTHORIZATION, other)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM api_keys WHERE key_hash LIKE 'irk_%'", Long.class))
                .isZero();
    }
}
