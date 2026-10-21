package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Business metrics: ingestion, the list against the day before, series, definitions, metric rules, isolation. */
class BusinessMetricApiTest extends IntegrationTest {

    private String admin;
    private long service;
    private String key;

    @BeforeEach
    void service() throws Exception {
        admin = login(createUser(Role.ADMIN));
        service = createService(admin, "boutique");
        key = createKey(admin, service);
    }

    private static String metric(String name, double value, Instant at) {
        return event("metric", at, "\"name\": \"" + name + "\", \"value\": " + value);
    }

    @Test
    void metricsAreIngestedListedAndComparedWithTheDayBefore() throws Exception {
        Instant now = Instant.now();
        var events = new ArrayList<String>();
        for (int i = 0; i < 6; i++) {
            events.add(metric("orders", 1, now.minus(Duration.ofMinutes(10 + i))));
        }
        events.add(metric("orders", 1, now.minus(Duration.ofHours(24)).minus(Duration.ofMinutes(20))));
        events.add(metric("orders", 1, now.minus(Duration.ofHours(24)).minus(Duration.ofMinutes(30))));
        events.add(metric("Orders!", 1, now));
        events.add(event("metric", now, "\"name\": \"orders\""));
        ingest(key, events)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(8))
                .andExpect(jsonPath("$.rejected.length()").value(2));

        mvc.perform(get("/api/business-metrics").header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("orders"))
                .andExpect(jsonPath("$[0].serviceName").value("boutique"))
                .andExpect(jsonPath("$[0].aggregation").value("SUM"))
                .andExpect(jsonPath("$[0].lastHour").value(6.0))
                .andExpect(jsonPath("$[0].sameHourBefore").value(2.0))
                .andExpect(jsonPath("$[0].strip.length()").value(48));

        String series = mvc.perform(
                        get("/api/business-metrics/" + service + "/orders").header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bucketMinutes").value(15))
                .andExpect(jsonPath("$.previousOffsetHours").value(24))
                .andReturn()
                .getResponse()
                .getContentAsString();
        double total = JsonPath.<java.util.List<Number>>read(series, "$.points[*].value").stream()
                .mapToDouble(Number::doubleValue)
                .sum();
        double previous = JsonPath.<java.util.List<Number>>read(series, "$.points[*].previous").stream()
                .mapToDouble(Number::doubleValue)
                .sum();
        org.assertj.core.api.Assertions.assertThat(total).isEqualTo(6.0);
        org.assertj.core.api.Assertions.assertThat(previous).isEqualTo(2.0);
        mvc.perform(get("/api/business-metrics/" + service + "/nope").header(AUTHORIZATION, admin))
                .andExpect(status().isNotFound());
    }

    @Test
    void aGaugeIsAveragedOnceDefined() throws Exception {
        Instant now = Instant.now();
        ingest(
                        key,
                        java.util.List.of(
                                metric("cart_value", 300, now.minusSeconds(60)),
                                metric("cart_value", 500, now.minusSeconds(30))))
                .andExpect(status().isAccepted());
        String viewer = login(createUser(Role.VIEWER));
        mvc.perform(put("/api/business-metrics/" + service + "/cart_value")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\": \"Panier moyen\", \"unit\": \"MAD\", \"aggregation\": \"AVG\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/business-metrics/" + service + "/cart_value")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\": \"Panier moyen\", \"unit\": \"MAD\", \"aggregation\": \"AVG\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/business-metrics").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$[0].label").value("Panier moyen"))
                .andExpect(jsonPath("$[0].unit").value("MAD"))
                .andExpect(jsonPath("$[0].lastHour").value(400.0))
                .andExpect(jsonPath("$[0].sameHourBefore").doesNotExist());
    }

    @Test
    void metricRulesAreValidated() throws Exception {
        String rule = """
                {"name": "%s", "kind": "%s", "pattern": "%s", "threshold": %s, "windowSeconds": 600,
                 "minRequests": 20, "severity": "CRITICAL", "enabled": true}
                """;
        mvc.perform(post("/api/rules/custom")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rule.formatted("Chute", "METRIC_DROP", "Orders", "0.5")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/rules/custom")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rule.formatted("Chute", "METRIC_DROP", "orders", "50")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/rules/custom")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rule.formatted("Chute", "METRIC_DROP", "orders", "0.5")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.minRequests").value(20));
        mvc.perform(post("/api/rules/custom")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rule.formatted("Peu", "METRIC_BELOW", "orders", "5")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.minRequests").value(1));
    }

    @Test
    void anotherOrganizationSeesNoneOfThem() throws Exception {
        ingest(key, java.util.List.of(metric("orders", 1, Instant.now()))).andExpect(status().isAccepted());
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
        mvc.perform(get("/api/business-metrics").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/business-metrics/" + service + "/orders").header(AUTHORIZATION, other))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/business-metrics/" + service + "/orders")
                        .header(AUTHORIZATION, other)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"aggregation\": \"AVG\"}"))
                .andExpect(status().isNotFound());
    }
}
