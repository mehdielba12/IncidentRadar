package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class UserApiTest extends IntegrationTest {

    private static final String NEW_USER = """
            {"email": "New@Example.com", "fullName": "New User", "role": "VIEWER", "password": "a-long-password-1"}
            """;

    @ParameterizedTest
    @EnumSource(
            value = Role.class,
            names = {"DEVELOPER", "VIEWER"})
    void onlyAdminsCanManageUsers(Role role) throws Exception {
        String token = login(createUser(role));

        mvc.perform(get("/api/users").header(AUTHORIZATION, token)).andExpect(status().isForbidden());
        createUser(token, NEW_USER).andExpect(status().isForbidden());
    }

    @Test
    void adminCreatesAUserWhoCanThenLogIn() throws Exception {
        String admin = login(createUser(Role.ADMIN));

        createUser(admin, NEW_USER)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("new@example.com"))
                .andExpect(jsonPath("$.role").value("VIEWER"));

        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("new@example.com", "a-long-password-1")))
                .andExpect(status().isOk());
    }

    @Test
    void duplicateEmailIsRejected() throws Exception {
        String admin = login(createUser(Role.ADMIN));

        createUser(admin, NEW_USER).andExpect(status().isCreated());
        createUser(admin, NEW_USER).andExpect(status().isConflict());
    }

    @Test
    void shortPasswordIsRejected() throws Exception {
        String admin = login(createUser(Role.ADMIN));

        createUser(admin, NEW_USER.replace("a-long-password-1", "short")).andExpect(status().isBadRequest());
    }

    @Test
    void deactivatingAUserEndsTheirSession() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        var developer = createUser(Role.DEVELOPER);
        String developerToken = login(developer);

        updateUser(admin, developer.getId(), "{\"active\": false}").andExpect(status().isOk());

        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, developerToken)).andExpect(status().isUnauthorized());
    }

    @Test
    void roleChangeEndsTheUsersSession() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        var developer = createUser(Role.DEVELOPER);
        String developerToken = login(developer);

        updateUser(admin, developer.getId(), "{\"role\": \"VIEWER\"}").andExpect(status().isOk());

        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, developerToken)).andExpect(status().isUnauthorized());
    }

    @Test
    void renamingAUserKeepsTheirSession() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        var developer = createUser(Role.DEVELOPER);
        String developerToken = login(developer);

        updateUser(admin, developer.getId(), "{\"fullName\": \"Renamed\"}").andExpect(status().isOk());

        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, developerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Renamed"));
    }

    @Test
    void adminCannotDemoteOrDeactivateThemselves() throws Exception {
        var admin = createUser(Role.ADMIN);
        String token = login(admin);

        updateUser(token, admin.getId(), "{\"active\": false}").andExpect(status().isBadRequest());
        updateUser(token, admin.getId(), "{\"role\": \"VIEWER\"}").andExpect(status().isBadRequest());
    }

    @Test
    void updatingAnUnknownUserReturns404() throws Exception {
        String admin = login(createUser(Role.ADMIN));

        updateUser(admin, 999_999L, "{\"fullName\": \"X\"}").andExpect(status().isNotFound());
    }

    private ResultActions createUser(String token, String json) throws Exception {
        return mvc.perform(post("/api/users")
                .header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions updateUser(String token, long id, String json) throws Exception {
        return mvc.perform(patch("/api/users/{id}", id)
                .header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }
}
