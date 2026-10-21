package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Acceptance criterion 03: the dashboard matches the metrics of controlled traffic.
 * 100 requests lasting 1..100 ms, 10 of them answered with a 500.
 */
class MetricsApiTest extends IntegrationTest {

    private String viewer;
    private long commandesId;

    @BeforeEach
    void sendControlledTraffic() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        commandesId = createService(admin, "commandes");
        createService(admin, "catalogue"); // no traffic at all
        String key = createKey(admin, commandesId);

        Instant base = Instant.now().minus(Duration.ofMinutes(10));
        var events = new ArrayList<String>();
        for (int i = 1; i <= 100; i++) {
            int status = i % 10 == 0 ? 500 : 200;
            events.add(event(
                    "request",
                    base.plusSeconds(i),
                    "\"route\": \"/api/orders\", \"status\": %d, \"durationMs\": %d".formatted(status, i)));
        }
        events.add(event("heartbeat", base.plusSeconds(120), ""));
        events.add(event("deployment", base, "\"version\": \"2.0.0\""));
        ingest(key, events).andExpect(status().isAccepted());

        viewer = login(createUser(Role.VIEWER));
    }

    @Test
    void overviewMatchesTheControlledTraffic() throws Exception {
        mvc.perform(get("/api/metrics/overview").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.services[1].name").value("commandes"))
                .andExpect(jsonPath("$.services[1].requestCount").value(100))
                .andExpect(jsonPath("$.services[1].errorCount").value(10))
                .andExpect(jsonPath("$.services[1].errorRate").value(closeTo(0.10, 1e-9)))
                // PostgreSQL percentile_cont over 1..100: 95 + 0.05 * (96 - 95)
                .andExpect(jsonPath("$.services[1].p95Ms").value(closeTo(95.05, 1e-9)))
                .andExpect(jsonPath("$.services[1].lastHeartbeat").isNotEmpty());
    }

    @Test
    void serviceWithoutTrafficReportsNoDataRatherThanHealthy() throws Exception {
        mvc.perform(get("/api/metrics/overview").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.services[0].name").value("catalogue"))
                .andExpect(jsonPath("$.services[0].requestCount").value(0))
                .andExpect(jsonPath("$.services[0].errorRate").value(nullValue()))
                .andExpect(jsonPath("$.services[0].p95Ms").value(nullValue()))
                .andExpect(jsonPath("$.services[0].lastHeartbeat").value(nullValue()));
    }

    @Test
    void timeSeriesCoversThePeriodAndAddsUpToTheTotal() throws Exception {
        String body = mvc.perform(get("/api/metrics/timeseries")
                        .param("serviceId", String.valueOf(commandesId))
                        .header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bucketSeconds").value(60))
                .andReturn()
                .getResponse()
                .getContentAsString();

        List<Integer> requests = JsonPath.read(body, "$.buckets[*].requests");
        assertThat(requests).hasSizeBetween(60, 61);
        assertThat(requests.stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
    }

    @Test
    void deploymentsAreListed() throws Exception {
        mvc.perform(get("/api/deployments").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].version").value("2.0.0"))
                .andExpect(jsonPath("$[0].serviceName").value("commandes"));
    }

    @Test
    void invalidPeriodsAreRejected() throws Exception {
        Instant now = Instant.now();
        mvc.perform(get("/api/metrics/overview")
                        .param("from", now.toString())
                        .param("to", now.minusSeconds(60).toString())
                        .header(AUTHORIZATION, viewer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/metrics/overview")
                        .param("from", now.minus(Duration.ofDays(8)).toString())
                        .header(AUTHORIZATION, viewer))
                .andExpect(status().isBadRequest());
    }

    @Test
    void metricsRequireAuthentication() throws Exception {
        mvc.perform(get("/api/metrics/overview")).andExpect(status().isUnauthorized());
    }
}
