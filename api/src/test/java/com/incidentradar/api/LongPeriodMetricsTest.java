package com.incidentradar.api;

import static org.hamcrest.Matchers.closeTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Periods longer than 3 hours read the per-minute rollups, then the raw requests of the minutes not rolled
 * up yet: totals are exact, p95 comes from the summed latency histograms. Calls between services are read
 * from their rollups too.
 */
class LongPeriodMetricsTest extends IntegrationTest {

    private String viewer;
    private long catalogue;
    private long commandes;

    @BeforeEach
    void rolledUpDayAndFreshRequests() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        catalogue = createService(admin, "catalogue");
        commandes = createService(admin, "commandes");

        // Rolled up by the worker until 10 minutes ago: 1 000 requests an hour ago, 900 in (25, 50] ms
        // and 100 in (100, 150]; 20 failed.
        Instant rolled = Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(600);
        jdbc.update(
                "INSERT INTO request_minutes (service_id, minute, requests, errors, latency_buckets)"
                        + " VALUES (?, ?, 1000, 20, '{0,0,0,900,0,0,100,0,0,0,0,0,0,0,0,0,0,0}'),"
                        + " (?, ?, 0, 0, '{0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0}')",
                catalogue,
                java.sql.Timestamp.from(rolled.minusSeconds(3600)),
                catalogue,
                java.sql.Timestamp.from(rolled.minusSeconds(60)));
        jdbc.update(
                "INSERT INTO service_calls (caller_id, callee_id, minute, calls, failed) VALUES (?, ?, ?, 600, 12)",
                commandes,
                catalogue,
                java.sql.Timestamp.from(rolled.minusSeconds(3600)));

        // Not rolled up yet: 100 requests 2 minutes ago, 10 failed.
        var fresh = new ArrayList<String>();
        for (int i = 0; i < 100; i++) {
            fresh.add(event(
                    "request",
                    Instant.now().minusSeconds(120),
                    "\"route\": \"/p\", \"status\": " + (i < 10 ? 500 : 200) + ", \"durationMs\": 40"));
        }
        ingest(createKey(admin, catalogue), fresh).andExpect(status().isAccepted());

        viewer = login(createUser(Role.VIEWER));
    }

    @Test
    void theOverviewOfADayAddsTheRollupsAndTheFreshRequests() throws Exception {
        Instant now = Instant.now();
        mvc.perform(get("/api/metrics/overview")
                        .param("from", now.minusSeconds(86_400).toString())
                        .param("to", now.toString())
                        .header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.services[0].name").value("catalogue"))
                .andExpect(jsonPath("$.services[0].requestCount").value(1100))
                .andExpect(jsonPath("$.services[0].errorCount").value(30))
                // 1 100 requests, the 1 045th is the 45th of the 100 in (100, 150]: 100 + 50 × 45 / 100.
                .andExpect(jsonPath("$.services[0].p95Ms").value(closeTo(122.5, 0.01)));
    }

    @Test
    void theChartOfADayIsBuiltFromTheRollups() throws Exception {
        Instant now = Instant.now();
        mvc.perform(get("/api/metrics/timeseries")
                        .param("serviceId", String.valueOf(catalogue))
                        .param("from", now.minusSeconds(86_400).toString())
                        .param("to", now.toString())
                        .header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bucketSeconds").value(1800))
                .andExpect(jsonPath("$.buckets.length()").value(49))
                .andExpect(jsonPath("$.buckets[?(@.requests == 1000)].p95Ms")
                        .value(org.hamcrest.Matchers.contains(closeTo(125.0, 0.01))));
    }

    @Test
    void theMapOfADayReadsTheRolledUpCalls() throws Exception {
        Instant now = Instant.now();
        mvc.perform(get("/api/topology")
                        .param("from", now.minusSeconds(86_400).toString())
                        .param("to", now.toString())
                        .header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$[0].callerId").value(commandes))
                .andExpect(jsonPath("$[0].calleeId").value(catalogue))
                .andExpect(jsonPath("$[0].calls").value(600))
                .andExpect(jsonPath("$[0].failedCalls").value(12));
    }
}
