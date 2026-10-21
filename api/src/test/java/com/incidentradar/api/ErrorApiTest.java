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
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Exception details at ingestion, and the error groups API (the worker builds the groups). */
class ErrorApiTest extends IntegrationTest {

    private static final String TRACE = "java.net.SocketTimeoutException: Read timed out\\n"
            + "\\tat com.shop.payment.PaymentClient.charge(PaymentClient.java:42)";

    private long group(long serviceId, String title, String status) {
        return jdbc.queryForObject("""
                INSERT INTO error_groups (service_id, fingerprint, title, exception_type, culprit, status, occurrences,
                                          first_seen, last_seen, first_version, last_version, sample_message, stack_trace)
                VALUES (?, md5(?), ?, 'java.net.SocketTimeoutException', 'com.shop.payment.PaymentClient.charge', ?, 3,
                        now() - interval '2 hours', now() - interval '5 minutes', '3.1.0', '3.2.0', 'Payment 98 failed',
                        'java.net.SocketTimeoutException: Read timed out')
                RETURNING id
                """, Long.class, serviceId, title, title, status);
    }

    private void occurrence(long serviceId, long groupId, String ago) {
        jdbc.update(
                "INSERT INTO log_events (service_id, event_id, ts, level, message, error_group_id)"
                        + " VALUES (?, gen_random_uuid(), now() - CAST(? AS interval), 'ERROR', 'Payment failed', ?)",
                serviceId,
                ago,
                groupId);
    }

    @Test
    void exceptionDetailsAreStoredAndShownOnLogs() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "paiements");
        String key = createKey(admin, service);
        String longTrace = "x".repeat(20_000);
        ingest(
                        key,
                        List.of(
                                event(
                                        "log",
                                        Instant.now(),
                                        "\"level\": \"ERROR\", \"message\": \"Payment failed\", \"exceptionType\": \"java.net.SocketTimeoutException\", \"stackTrace\": \""
                                                + TRACE + "\""),
                                event(
                                        "log",
                                        Instant.now(),
                                        "\"level\": \"ERROR\", \"message\": \"Huge\", \"stackTrace\": \"" + longTrace
                                                + "\"")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(2));

        Map<String, Object> stored =
                jdbc.queryForMap("SELECT exception_type, stack_trace FROM log_events WHERE message = 'Payment failed'");
        assertThat(stored.get("exception_type")).isEqualTo("java.net.SocketTimeoutException");
        assertThat((String) stored.get("stack_trace")).contains("PaymentClient.charge(PaymentClient.java:42)");
        assertThat(jdbc.queryForObject(
                        "SELECT length(stack_trace) FROM log_events WHERE message = 'Huge'", Integer.class))
                .isEqualTo(16_000);

        mvc.perform(get("/api/logs").header(AUTHORIZATION, admin).param("q", "Payment"))
                .andExpect(jsonPath("$.items[0].exceptionType").value("java.net.SocketTimeoutException"));
    }

    @Test
    void groupsAreListedDetailedAndTriaged() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        String viewer = login(createUser(Role.VIEWER));
        long service = createService(admin, "paiements");
        long timeout = group(service, "SocketTimeoutException : Payment <n> failed", "UNRESOLVED");
        long ignored = group(service, "Noise <n>", "IGNORED");
        occurrence(service, timeout, "10 minutes");
        occurrence(service, timeout, "70 minutes");
        occurrence(service, timeout, "3 days");

        mvc.perform(get("/api/errors").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(timeout))
                .andExpect(jsonPath("$[0].serviceName").value("paiements"))
                .andExpect(jsonPath("$[0].culprit").value("com.shop.payment.PaymentClient.charge"))
                .andExpect(jsonPath("$[0].lastDay.length()").value(24))
                .andExpect(jsonPath("$[0].lastDay.sum()").value(2.0));
        mvc.perform(get("/api/errors").param("status", "ALL").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/errors")
                        .param("q", "noise")
                        .param("status", "IGNORED")
                        .header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$[0].id").value(ignored));

        mvc.perform(get("/api/errors/" + timeout).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stackTrace").value("java.net.SocketTimeoutException: Read timed out"))
                .andExpect(jsonPath("$.occurrences.length()").value(3))
                .andExpect(jsonPath("$.occurrences24h").value(2))
                .andExpect(jsonPath("$.occurrences7d").value(3))
                .andExpect(jsonPath("$.perHour.length()").value(169));

        mvc.perform(post("/api/errors/" + timeout + "/status")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"RESOLVED\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/errors/" + timeout + "/status")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"FIXED\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/errors/" + timeout + "/status")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.group.status").value("RESOLVED"))
                .andExpect(jsonPath("$.group.resolvedAt").exists());
    }

    @Test
    void anotherOrganizationSeesNoneOfThem() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "paiements");
        long timeout = group(service, "SocketTimeoutException", "UNRESOLVED");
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
        mvc.perform(get("/api/errors").param("status", "ALL").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/errors/" + timeout).header(AUTHORIZATION, other)).andExpect(status().isNotFound());
        mvc.perform(post("/api/errors/" + timeout + "/status")
                        .header(AUTHORIZATION, other)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"IGNORED\"}"))
                .andExpect(status().isNotFound());
    }
}
