package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class IngestApiTest extends IntegrationTest {

    private String admin;
    private long serviceId;
    private String key;

    @BeforeEach
    void setUpService() throws Exception {
        admin = login(createUser(Role.ADMIN));
        serviceId = createService(admin, "commandes");
        key = createKey(admin, serviceId);
    }

    private List<String> oneOfEachType() {
        Instant now = Instant.now();
        return List.of(
                event("log", now, "\"level\": \"error\", \"message\": \"Payment failed\", \"requestId\": \"r-1\""),
                event("request", now, "\"route\": \"/api/orders/{id}\", \"status\": 500, \"durationMs\": 120"),
                event("heartbeat", now, ""),
                event("deployment", now, "\"version\": \"1.4.2\", \"description\": \"Release\""));
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    @Test
    void storesEveryEventType() throws Exception {
        ingest(key, oneOfEachType())
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(4))
                .andExpect(jsonPath("$.duplicates").value(0))
                .andExpect(jsonPath("$.rejected").isEmpty());

        assertThat(count("log_events")).isEqualTo(1);
        assertThat(count("request_metrics")).isEqualTo(1);
        assertThat(count("heartbeats")).isEqualTo(1);
        assertThat(count("deployments")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT level FROM log_events", String.class))
                .isEqualTo("ERROR");
    }

    @Test
    void resendingABatchStoresNothingTwice() throws Exception {
        var batch = oneOfEachType();
        ingest(key, batch).andExpect(status().isAccepted());

        ingest(key, batch)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(0))
                .andExpect(jsonPath("$.duplicates").value(4));
        assertThat(count("request_metrics")).isEqualTo(1);
    }

    @Test
    void invalidEventsAreRejectedIndividually() throws Exception {
        Instant now = Instant.now();
        var batch = List.of(
                event("heartbeat", now, ""),
                event("log", now, "\"level\": \"LOUD\", \"message\": \"x\""),
                event("request", now, "\"route\": \"no-slash\", \"status\": 200, \"durationMs\": 5"),
                event("heartbeat", now.minus(Duration.ofDays(8)), ""),
                event("heartbeat", now.plus(Duration.ofHours(1)), ""),
                event("metric", now, ""));

        ingest(key, batch)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected.length()").value(5))
                .andExpect(jsonPath("$.rejected[0].index").value(1));
    }

    @Test
    void aNullCharacterInALogDoesNotFailTheBatch() throws Exception {
        Instant now = Instant.now();
        var batch = List.of(
                event("log", now, "\"level\": \"ERROR\", \"message\": \"bad\\u0000byte\""),
                event("heartbeat", now, ""));

        ingest(key, batch)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(2));
        assertThat(jdbc.queryForObject("SELECT message FROM log_events", String.class))
                .isEqualTo("badbyte");
    }

    @Test
    void missingOrUnknownKeyIsRejected() throws Exception {
        ingest(null, oneOfEachType()).andExpect(status().isUnauthorized());
        ingest("ir_abcdefgh_" + "x".repeat(43), oneOfEachType()).andExpect(status().isUnauthorized());
        ingest(key.substring(0, key.length() - 1) + "Z", oneOfEachType()).andExpect(status().isUnauthorized());
        assertThat(count("heartbeats")).isZero();
    }

    @Test
    void revokedKeyIsRejected() throws Exception {
        mvc.perform(post("/api/services/{id}/keys/1/revoke", serviceId).header(AUTHORIZATION, admin))
                .andExpect(status().isOk());

        ingest(key, oneOfEachType()).andExpect(status().isUnauthorized());
    }

    @Test
    void keysOfADisabledServiceAreRejected() throws Exception {
        mvc.perform(patch("/api/services/{id}", serviceId)
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\": false}"))
                .andExpect(status().isOk());

        ingest(key, oneOfEachType()).andExpect(status().isUnauthorized());
    }

    @Test
    void oversizedBatchIsRejected() throws Exception {
        var batch = Collections.nCopies(501, event("heartbeat", Instant.now(), ""));

        ingest(key, batch).andExpect(status().isContentTooLarge());
    }

    @Test
    void keysAndUserTokensAreNotInterchangeable() throws Exception {
        mvc.perform(get("/api/services").header("X-Ingestion-Key", key)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/ingest/batch")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"events\": [" + event("heartbeat", Instant.now(), "") + "]}"))
                .andExpect(status().isUnauthorized());
    }
}
