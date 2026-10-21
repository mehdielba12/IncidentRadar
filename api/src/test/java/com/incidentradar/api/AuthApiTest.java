package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class AuthApiTest extends IntegrationTest {

    @Test
    void healthEndpointIsPublic() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void kubernetesProbesArePublic() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    @Test
    void thePublicDemoIsOffByDefault() throws Exception {
        mvc.perform(get("/api/demo")).andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(post("/api/demo/session").header("X-Requested-With", "IncidentRadar"))
                .andExpect(status().isNotFound());
    }

    @Test
    void loggedInUserCanReadOwnProfile() throws Exception {
        var user = createUser(Role.DEVELOPER);

        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, login(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.getEmail()))
                .andExpect(jsonPath("$.role").value("DEVELOPER"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void loginIgnoresEmailCase() throws Exception {
        var user = createUser(Role.VIEWER);

        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(user.getEmail().toUpperCase(), PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"));
    }

    @Test
    void failedLoginsDoNotRevealWhetherTheAccountExists() throws Exception {
        createUser(Role.DEVELOPER, "active@example.com", true);
        createUser(Role.DEVELOPER, "disabled@example.com", false);

        String[][] attempts = {
            {"active@example.com", "wrong-password-123"},
            {"nobody@example.com", PASSWORD},
            {"disabled@example.com", PASSWORD},
        };
        for (String[] attempt : attempts) {
            mvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(credentials(attempt[0], attempt[1])))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.detail").value("Invalid credentials"));
        }
    }

    @Test
    void passwordsAreStoredHashed() {
        var user = createUser(Role.VIEWER);

        assertThat(user.getPasswordHash()).doesNotContain(PASSWORD).startsWith("{bcrypt}");
    }

    @Test
    void requestsWithoutValidTokenAreRejected() throws Exception {
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesTheToken() throws Exception {
        String token = login(createUser(Role.DEVELOPER));

        mvc.perform(post("/api/auth/logout").header(AUTHORIZATION, token)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, token)).andExpect(status().isUnauthorized());
    }
}
