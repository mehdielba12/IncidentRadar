package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class ServiceApiTest extends IntegrationTest {

    @Test
    void everyRoleCanListServicesButOnlyAdminsCanCreateThem() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        createService(admin, "catalogue");
        String viewer = login(createUser(Role.VIEWER));

        mvc.perform(get("/api/services").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("catalogue"));
        mvc.perform(post("/api/services")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"other\", \"environment\": \"STAGING\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void serviceNamesAreUniqueAndValidated() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        createService(admin, "catalogue");

        for (String body : new String[] {
            "{\"name\": \"catalogue\", \"environment\": \"PRODUCTION\"}",
            "{\"name\": \"Not Valid!\", \"environment\": \"PRODUCTION\"}",
            "{\"name\": \"orders\"}"
        }) {
            var expected = body.contains("\"catalogue\"") ? status().isConflict() : status().isBadRequest();
            mvc.perform(post("/api/services")
                            .header(AUTHORIZATION, admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(expected);
        }
    }

    @Test
    void createdKeyIsShownOnceThenOnlyItsPrefix() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long serviceId = createService(admin, "catalogue");
        String key = createKey(admin, serviceId);

        mvc.perform(get("/api/services/{id}/keys", serviceId).header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].prefix").value(key.substring(3, 11)))
                .andExpect(jsonPath("$[0].key").doesNotExist())
                .andExpect(jsonPath("$[0].revokedAt").isEmpty());
    }

    @Test
    void adminCanRevokeAKeyAndDisableAService() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long serviceId = createService(admin, "catalogue");
        createKey(admin, serviceId);

        mvc.perform(post("/api/services/{id}/keys/1/revoke", serviceId).header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedAt").isNotEmpty());
        mvc.perform(patch("/api/services/{id}", serviceId)
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void developerCannotManageKeys() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long serviceId = createService(admin, "catalogue");
        String developer = login(createUser(Role.DEVELOPER));

        mvc.perform(post("/api/services/{id}/keys", serviceId).header(AUTHORIZATION, developer))
                .andExpect(status().isForbidden());
    }
}
