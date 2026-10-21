package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** The data behind the incident statistics and the log volume chart. */
class StatsApiTest extends IntegrationTest {

    private long incident(
            long serviceId, String rule, String severity, String openedAgo, String takenAfter, String resolvedAfter) {
        long id = jdbc.queryForObject(
                """
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       trigger_values, status, resolved_at)
                SELECT ?, id, 'x', ?, now() - CAST(? AS interval), now(), '{}',
                       CASE WHEN CAST(? AS interval) IS NULL THEN 'OPEN' ELSE 'RESOLVED' END,
                       now() - CAST(? AS interval) + CAST(? AS interval)
                FROM alert_rules WHERE organization_id = 1 AND type = ?
                RETURNING id
                """, Long.class, serviceId, severity, openedAgo, resolvedAfter, openedAgo, resolvedAfter, rule);
        if (takenAfter != null) {
            jdbc.update(
                    "INSERT INTO incident_events (incident_id, type, payload, created_at)"
                            + " SELECT id, 'ASSIGNED', '{}', first_detected_at + CAST(? AS interval) FROM incidents WHERE id = ?",
                    takenAfter,
                    id);
        }
        return id;
    }

    @Test
    void statsCountPerDayAndMeasureTimesToTakeChargeAndResolve() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long catalogue = createService(admin, "catalogue");
        long orders = createService(admin, "commandes");
        incident(catalogue, "HIGH_ERROR_RATE", "CRITICAL", "2 hours", "4 minutes", "40 minutes");
        incident(catalogue, "HIGH_LATENCY", "WARNING", "3 days", "10 minutes", "20 minutes");
        incident(orders, "HIGH_ERROR_RATE", "CRITICAL", "1 hour", null, null);
        incident(orders, "HIGH_ERROR_RATE", "CRITICAL", "40 days", null, "1 hour"); // outside 30 days

        mvc.perform(get("/api/incidents/stats").header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(30))
                .andExpect(jsonPath("$.opened").value(3))
                .andExpect(jsonPath("$.resolved").value(2))
                .andExpect(jsonPath("$.stillOpen").value(1))
                .andExpect(jsonPath("$.mttaSeconds").value(420.0)) // median of 4 and 10 minutes
                .andExpect(jsonPath("$.mttrSeconds").value(1800.0)) // median of 20 and 40 minutes
                .andExpect(jsonPath("$.perDay.length()").value(30))
                .andExpect(jsonPath("$.byService[0].serviceName").value("catalogue"))
                .andExpect(jsonPath("$.byService[0].incidents").value(2))
                .andExpect(jsonPath("$.byRule[0].ruleType").value("HIGH_ERROR_RATE"))
                .andExpect(jsonPath("$.byRule[0].incidents").value(2));

        String body = mvc.perform(get("/api/incidents/stats?days=7").header(AUTHORIZATION, admin))
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<Integer> critical = JsonPath.read(body, "$.perDay[*].critical");
        List<Integer> warning = JsonPath.read(body, "$.perDay[*].warning");
        assertThat(critical).hasSize(7);
        assertThat(critical.stream().mapToInt(Integer::intValue).sum()).isEqualTo(2);
        assertThat(warning.stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);

        mvc.perform(get("/api/incidents/stats?days=365").header(AUTHORIZATION, admin))
                .andExpect(status().isBadRequest());
    }

    @Test
    void statsAndHistogramsStayWithinTheOrganization() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long catalogue = createService(admin, "catalogue");
        incident(catalogue, "HIGH_ERROR_RATE", "CRITICAL", "1 hour", null, null);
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

        mvc.perform(get("/api/incidents/stats").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.opened").value(0))
                .andExpect(jsonPath("$.byService.length()").value(0));
        ingest(
                        createKey(admin, catalogue),
                        List.of(event("log", Instant.now(), "\"level\": \"ERROR\", \"message\": \"x\"")))
                .andExpect(status().isAccepted());
        String histogram = mvc.perform(get("/api/logs/histogram").header(AUTHORIZATION, other))
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<Integer> errors = JsonPath.read(histogram, "$.buckets[*].error");
        assertThat(errors.stream().mapToInt(Integer::intValue).sum()).isZero();
    }

    @Test
    void theLogHistogramSplitsLevelsAndKeepsTheOtherFilters() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long catalogue = createService(admin, "catalogue");
        long orders = createService(admin, "commandes");
        Instant now = Instant.now();
        ingest(
                        createKey(admin, catalogue),
                        List.of(
                                event("log", now.minusSeconds(30), "\"level\": \"ERROR\", \"message\": \"timeout a\""),
                                event("log", now.minusSeconds(20), "\"level\": \"ERROR\", \"message\": \"timeout b\""),
                                event("log", now.minusSeconds(10), "\"level\": \"WARN\", \"message\": \"slow\"")))
                .andExpect(status().isAccepted());
        ingest(createKey(admin, orders), List.of(event("log", now, "\"level\": \"INFO\", \"message\": \"timeout c\"")))
                .andExpect(status().isAccepted());

        String body = mvc.perform(get("/api/logs/histogram?serviceId=" + catalogue + "&level=ERROR")
                        .header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bucketSeconds").value(60))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(sum(body, "error")).isEqualTo(2);
        assertThat(sum(body, "warn")).isEqualTo(1); // the level filter does not apply to the chart
        assertThat(sum(body, "info")).isZero(); // the service filter does

        String text = mvc.perform(get("/api/logs/histogram?q=timeout").header(AUTHORIZATION, admin))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(sum(text, "error") + sum(text, "info")).isEqualTo(3);
        assertThat(sum(text, "warn")).isZero();
    }

    private static int sum(String body, String level) {
        List<Integer> values = JsonPath.read(body, "$.buckets[*]." + level);
        return values.stream().mapToInt(Integer::intValue).sum();
    }
}
