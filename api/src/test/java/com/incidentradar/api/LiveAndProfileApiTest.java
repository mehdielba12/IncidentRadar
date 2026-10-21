package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;

/** Live events (SSE), the profile, invitations and the dashboard sparklines. */
class LiveAndProfileApiTest extends IntegrationTest {

    private long openIncident(long serviceId) {
        return jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       trigger_values)
                SELECT ?, id, 'Erreurs', 'CRITICAL', now(), now(), '{}' FROM alert_rules
                WHERE organization_id = 1 AND type = 'HIGH_ERROR_RATE'
                RETURNING id
                """, Long.class, serviceId);
    }

    private static String waitFor(MockHttpServletResponse response, String text) throws Exception {
        for (int i = 0; i < 100; i++) {
            String body = response.getContentAsString();
            if (body.contains(text)) {
                return body;
            }
            Thread.sleep(100);
        }
        return response.getContentAsString();
    }

    // --- live events ---------------------------------------------------------------------------------

    @Test
    void anIncidentOpenedByAnyProcessIsPushedToItsOrganizationOnly() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "catalogue");
        String other = signup();

        MvcResult mine = mvc.perform(get("/api/events").header(AUTHORIZATION, admin))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult theirs = mvc.perform(get("/api/events").header(AUTHORIZATION, other))
                .andExpect(request().asyncStarted())
                .andReturn();

        // Written straight to the database, as the worker does: the trigger announces it.
        long id = openIncident(service);

        String body = waitFor(mine.getResponse(), "incident-opened");
        assertThat(body).contains("event:ready", "event:incident-opened", "\"id\":" + id, "\"severity\":\"CRITICAL\"");
        jdbc.update("UPDATE incidents SET status = 'RESOLVED', resolved_at = now() WHERE id = ?", id);
        assertThat(waitFor(mine.getResponse(), "RESOLVED")).contains("event:incident-changed");

        assertThat(theirs.getResponse().getContentAsString())
                .contains("event:ready")
                .doesNotContain("incident-");
    }

    @Test
    void theEventStreamNeedsASession() throws Exception {
        mvc.perform(get("/api/events")).andExpect(status().isUnauthorized());
    }

    // --- profile ---------------------------------------------------------------------------------------

    @Test
    void usersEditTheirNameAndPreferences() throws Exception {
        String viewer = login(createUser(Role.VIEWER));
        mvc.perform(patch("/api/auth/me")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\": \" Nadia \", \"locale\": \"en\", \"theme\": \"dark\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Nadia"))
                .andExpect(jsonPath("$.locale").value("en"))
                .andExpect(jsonPath("$.theme").value("dark"));
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.theme").value("dark"));
        mvc.perform(patch("/api/auth/me")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"locale\": \"\", \"theme\": \"neon\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/auth/me")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"locale\": \"\"}"))
                .andExpect(jsonPath("$.locale").doesNotExist());
    }

    @Test
    void changingThePasswordNeedsTheCurrentOneAndEndsOtherSessions() throws Exception {
        var user = createUser(Role.DEVELOPER);
        String session = login(user);
        String otherSession = login(user);
        String newPassword = "another-long-password";

        mvc.perform(post("/api/auth/password")
                        .header(AUTHORIZATION, session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\": \"wrong\", \"newPassword\": \"%s\"}".formatted(newPassword)))
                .andExpect(status().isBadRequest());
        var response = mvc.perform(post("/api/auth/password")
                        .header(AUTHORIZATION, session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\": \"%s\", \"newPassword\": \"%s\"}"
                                .formatted(PASSWORD, newPassword)))
                .andExpect(status().isNoContent())
                .andReturn()
                .getResponse();

        assertThat(response.getHeader("Set-Cookie")).contains("ir_session=");
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, otherSession)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(user.getEmail(), newPassword)))
                .andExpect(status().isOk());
    }

    @Test
    void wrongCurrentPasswordsAreLimited() throws Exception {
        String session = login(createUser(Role.VIEWER));
        String wrong = "{\"currentPassword\": \"wrong\", \"newPassword\": \"another-long-password\"}";
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/auth/password")
                            .header(AUTHORIZATION, session)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(wrong))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/auth/password")
                        .header(AUTHORIZATION, session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(wrong))
                .andExpect(status().isTooManyRequests());
    }

    // --- invitations -----------------------------------------------------------------------------------

    @Test
    void anInvitedColleagueJoinsTheOrganizationWithTheChosenRole() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        String body = mvc.perform(post("/api/invitations")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"Lina@Example.com\", \"role\": \"DEVELOPER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.invitation.email").value("lina@example.com"))
                .andExpect(jsonPath("$.invitation.status").value("PENDING"))
                .andExpect(jsonPath("$.emailed").value(false))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String link = JsonPath.read(body, "$.link");
        String token = link.substring(link.lastIndexOf('/') + 1);
        assertThat(jdbc.queryForObject("SELECT token_hash FROM invitations", String.class))
                .doesNotContain(token)
                .hasSize(64);

        mvc.perform(get("/api/invitations/accept/" + token))
                .andExpect(jsonPath("$.organizationName").value("IncidentRadar"))
                .andExpect(jsonPath("$.role").value("DEVELOPER"));
        String accepted = mvc.perform(post("/api/invitations/accept")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\": \"%s\", \"fullName\": \"Lina\", \"password\": \"%s\"}"
                                .formatted(token, PASSWORD)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String lina = "Bearer " + JsonPath.read(accepted, "$.accessToken");
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, lina))
                .andExpect(jsonPath("$.role").value("DEVELOPER"))
                .andExpect(jsonPath("$.organization.id").value(1));

        // A link works once.
        mvc.perform(get("/api/invitations/accept/" + token)).andExpect(status().isGone());
        mvc.perform(get("/api/invitations").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$[0].status").value("ACCEPTED"));
    }

    @Test
    void invitationsCanBeRevokedAndStayWithinTheOrganization() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        String body = mvc.perform(post("/api/invitations")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"sam@example.com\", \"role\": \"VIEWER\"}"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.invitation.id")).longValue();
        String link = JsonPath.read(body, "$.link");

        String other = signup();
        mvc.perform(delete("/api/invitations/{id}", id).header(AUTHORIZATION, other))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/invitations").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(0));

        mvc.perform(delete("/api/invitations/{id}", id).header(AUTHORIZATION, admin))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/invitations/accept/" + link.substring(link.lastIndexOf('/') + 1)))
                .andExpect(status().isGone());
        String viewer = login(createUser(Role.VIEWER));
        mvc.perform(post("/api/invitations")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"x@example.com\", \"role\": \"ADMIN\"}"))
                .andExpect(status().isForbidden());
    }

    // --- sparklines ------------------------------------------------------------------------------------

    @Test
    void sparklinesGiveEachServiceItsSeries() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "catalogue");
        String key = createKey(admin, service);
        Instant now = Instant.now();
        ingest(
                        key,
                        List.of(
                                event(
                                        "request",
                                        now.minusSeconds(30),
                                        "\"route\": \"/a\", \"status\": 500, \"durationMs\": 5"),
                                event(
                                        "request",
                                        now.minusSeconds(20),
                                        "\"route\": \"/a\", \"status\": 200, \"durationMs\": 5")))
                .andExpect(status().isAccepted());

        String body = mvc.perform(get("/api/metrics/sparklines").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].serviceId").value(service))
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<Integer> requests = JsonPath.read(body, "$[0].requests");
        assertThat(requests.stream().mapToInt(Integer::intValue).sum()).isEqualTo(2);
        mvc.perform(get("/api/metrics/sparklines").header(AUTHORIZATION, signup()))
                .andExpect(jsonPath("$.length()").value(0));
    }

    private int signups;

    private String signup() throws Exception {
        String body = mvc.perform(post("/api/auth/signup")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "Other", "fullName": "O", "email": "o%d@other.test", "password": "%s"}
                                """.formatted(++signups, PASSWORD)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }
}
