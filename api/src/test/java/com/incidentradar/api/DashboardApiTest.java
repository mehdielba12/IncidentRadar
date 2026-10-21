package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Custom dashboards: composed by developers, read by everyone, checked widget by widget, kept per organization. */
class DashboardApiTest extends IntegrationTest {

    private String admin;
    private long service;

    @BeforeEach
    void admin() throws Exception {
        admin = login(createUser(Role.ADMIN));
        service = createService(admin, "paiements");
    }

    private String body(String name, String widgets) {
        return "{\"name\": \"" + name + "\", \"widgets\": [" + widgets + "]}";
    }

    private String chart(String id, long serviceId, String metric, int width) {
        return """
                {"id": "%s", "type": "SERVICE_CHART", "serviceId": %d, "metric": "%s", "width": %d}""".formatted(id, serviceId, metric, width);
    }

    private long create(String token, String json) throws Exception {
        String response = mvc.perform(post("/api/dashboards")
                        .header(AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return ((Number) JsonPath.read(response, "$.id")).longValue();
    }

    @Test
    void aDeveloperComposesADashboardThatEveryoneReads() throws Exception {
        String developer = login(createUser(Role.DEVELOPER));
        long id = create(
                developer,
                body(
                        "Paiements",
                        chart("a", service, "errorRate", 2)
                                + ", {\"id\": \"b\", \"type\": \"INCIDENTS\", \"width\": 1}"
                                + ", {\"id\": \"c\", \"type\": \"NOTE\", \"text\": \"**Astreinte** : voir le runbook\", \"width\": 3}"));

        String viewer = login(createUser(Role.VIEWER));
        mvc.perform(get("/api/dashboards").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$[0].name").value("Paiements"))
                .andExpect(jsonPath("$[0].widgetCount").value(3));
        mvc.perform(get("/api/dashboards/" + id).header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.widgets[0].metric").value("errorRate"))
                .andExpect(jsonPath("$.widgets[0].width").value(2))
                .andExpect(jsonPath("$.widgets[2].text").value("**Astreinte** : voir le runbook"));

        // Reordered and renamed.
        mvc.perform(put("/api/dashboards/" + id)
                        .header(AUTHORIZATION, developer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(
                                "Paiements (prod)",
                                "{\"id\": \"b\", \"type\": \"INCIDENTS\", \"width\": 1}, "
                                        + chart("a", service, "p95", 2))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Paiements (prod)"))
                .andExpect(jsonPath("$.widgets[0].id").value("b"))
                .andExpect(jsonPath("$.widgets[1].metric").value("p95"));

        // A viewer reads, never writes.
        mvc.perform(put("/api/dashboards/" + id)
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("X", "")))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/dashboards/" + id).header(AUTHORIZATION, viewer))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/dashboards/" + id).header(AUTHORIZATION, developer))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/dashboards/" + id).header(AUTHORIZATION, viewer)).andExpect(status().isNotFound());
    }

    @Test
    void widgetsAreCheckedAgainstWhatTheyNeed() throws Exception {
        String[] invalid = {
            "{\"id\": \"a\", \"type\": \"SERVICE_CHART\", \"metric\": \"p95\", \"width\": 1}", // no service
            chart("a", service, "cpu", 1), // unknown metric
            chart("a", service, "p95", 4), // too wide
            "{\"id\": \"a\", \"type\": \"BUSINESS_METRIC\", \"serviceId\": " + service + ", \"width\": 1}",
            "{\"id\": \"a\", \"type\": \"NOTE\", \"text\": \" \", \"width\": 1}",
            "{\"id\": \"a\", \"type\": \"CLOCK\", \"width\": 1}",
            "{\"id\": \"a b\", \"type\": \"INCIDENTS\", \"width\": 1}",
            chart("a", service, "p95", 1) + ", " + chart("a", service, "requests", 1), // duplicate id
            chart("a", 999_999, "p95", 1), // not a service of the organization
        };
        for (String widgets : invalid) {
            mvc.perform(post("/api/dashboards")
                            .header(AUTHORIZATION, admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("Invalide", widgets)))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void anotherOrganizationSeesNothingAndCannotUseItsServices() throws Exception {
        long id = create(admin, body("Paiements", chart("a", service, "requests", 1)));
        String response = mvc.perform(post("/api/auth/signup")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "Other", "fullName": "O", "email": "o@other.test", "password": "%s"}
                                """.formatted(PASSWORD)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String other = "Bearer " + JsonPath.read(response, "$.accessToken");

        mvc.perform(get("/api/dashboards").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/dashboards/" + id).header(AUTHORIZATION, other)).andExpect(status().isNotFound());
        mvc.perform(put("/api/dashboards/" + id)
                        .header(AUTHORIZATION, other)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("Pris", "")))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/dashboards/" + id).header(AUTHORIZATION, other))
                .andExpect(status().isNotFound());
        // Its own dashboard cannot point at this organization's service.
        mvc.perform(post("/api/dashboards")
                        .header(AUTHORIZATION, other)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("Espion", chart("a", service, "requests", 1))))
                .andExpect(status().isBadRequest());
    }
}
