package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The war room: live chat, roles, public updates on the status page, and isolation. */
class WarRoomApiTest extends IntegrationTest {

    private User developerUser;
    private String admin;
    private String developer;
    private String viewer;
    private long incident;

    private ResultActions send(String token, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String waitFor(MockHttpServletResponse response, String text) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (response.getContentAsString().contains(text)) {
                break;
            }
            Thread.sleep(100);
        }
        return response.getContentAsString();
    }

    @BeforeEach
    void incident() throws Exception {
        admin = login(createUser(Role.ADMIN));
        developerUser = createUser(Role.DEVELOPER);
        developer = login(developerUser);
        viewer = login(createUser(Role.VIEWER));
        long service = createService(admin, "paiements");
        incident = jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at, trigger_values)
                SELECT ?, id, 'Erreurs sur paiements', 'CRITICAL', now(), now(), '{}' FROM alert_rules
                WHERE organization_id = 1 AND type = 'HIGH_ERROR_RATE' RETURNING id
                """, Long.class, service);
    }

    private String base() {
        return "/api/incidents/" + incident + "/war-room";
    }

    @Test
    void messagesArePostedReadByEveryoneAndPushedLive() throws Exception {
        var live = mvc.perform(get("/api/events").header(AUTHORIZATION, viewer))
                .andExpect(request().asyncStarted())
                .andReturn();

        send(viewer, post(base() + "/messages"), "{\"text\": \"je regarde\"}").andExpect(status().isForbidden());
        send(developer, post(base() + "/messages"), "{\"text\": \"  Je prends les logs de paiements  \"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.text").value("Je prends les logs de paiements"))
                .andExpect(jsonPath("$.authorName").value(developerUser.getFullName()));
        send(developer, post(base() + "/messages"), "{\"text\": \"\"}").andExpect(status().isBadRequest());

        assertThat(waitFor(live.getResponse(), "war-room")).contains("event:war-room", "\"id\":" + incident);
        mvc.perform(get(base()).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.participants[0].name").value(developerUser.getFullName()))
                .andExpect(jsonPath("$.commander").doesNotExist());
    }

    @Test
    void rolesGoToDevelopersOrAdministratorsAndAreRecorded() throws Exception {
        long viewerId = jdbc.queryForObject("SELECT id FROM users WHERE role = 'VIEWER'", Long.class);
        send(developer, put(base() + "/roles"), "{\"commanderId\": " + viewerId + "}")
                .andExpect(status().isBadRequest());
        send(developer, put(base() + "/roles"), "{\"commanderId\": " + developerUser.getId() + ", \"commsId\": null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commander.id").value(developerUser.getId()))
                .andExpect(jsonPath("$.comms").doesNotExist());
        // Same roles again: nothing new in the history.
        send(developer, put(base() + "/roles"), "{\"commanderId\": " + developerUser.getId() + "}")
                .andExpect(status().isOk());
        send(admin, put(base() + "/roles"), "{\"commanderId\": null}").andExpect(status().isOk());

        assertThat(jdbc.queryForList(
                        "SELECT payload ->> 'name' FROM incident_events WHERE incident_id = ? AND type = 'ROLE_ASSIGNED' ORDER BY id",
                        String.class,
                        incident))
                .containsExactly(developerUser.getFullName(), null);
    }

    @Test
    void publicUpdatesAppearOnTheStatusPage() throws Exception {
        send(admin, put("/api/organization/status-page"), "{\"enabled\": true, \"slug\": \"boutique\"}")
                .andExpect(status().isOk());
        send(viewer, post(base() + "/status-updates"), "{\"status\": \"INVESTIGATING\", \"message\": \"x\"}")
                .andExpect(status().isForbidden());
        send(developer, post(base() + "/status-updates"), "{\"status\": \"FIXED\", \"message\": \"x\"}")
                .andExpect(status().isBadRequest());
        send(
                        developer,
                        post(base() + "/status-updates"),
                        "{\"status\": \"INVESTIGATING\", \"message\": \"Paiements lents, nous cherchons.\"}")
                .andExpect(status().isCreated());
        send(
                        developer,
                        post(base() + "/status-updates"),
                        "{\"status\": \"IDENTIFIED\", \"message\": \"Fournisseur de paiement en panne.\"}")
                .andExpect(status().isCreated());

        mvc.perform(get("/api/status/boutique"))
                .andExpect(jsonPath("$.incidents[0].updates.length()").value(2))
                .andExpect(jsonPath("$.incidents[0].updates[0].status").value("IDENTIFIED"))
                .andExpect(jsonPath("$.incidents[0].updates[0].message").value("Fournisseur de paiement en panne."));
        mvc.perform(get(base()).header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.updates.length()").value(2));
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM incident_events WHERE incident_id = ? AND type = 'PUBLIC_UPDATE'",
                        Long.class,
                        incident))
                .isEqualTo(2L);
    }

    @Test
    void anotherOrganizationCannotEnter() throws Exception {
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
        mvc.perform(get(base()).header(AUTHORIZATION, other)).andExpect(status().isNotFound());
        send(other, post(base() + "/messages"), "{\"text\": \"coucou\"}").andExpect(status().isNotFound());
        send(other, put(base() + "/roles"), "{\"commanderId\": null}").andExpect(status().isNotFound());
        send(
                        admin,
                        put(base() + "/roles"),
                        "{\"commanderId\": "
                                + JsonPath.read(
                                        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, other))
                                                .andReturn()
                                                .getResponse()
                                                .getContentAsString(),
                                        "$.id")
                                + "}")
                .andExpect(status().isBadRequest());
    }
}
