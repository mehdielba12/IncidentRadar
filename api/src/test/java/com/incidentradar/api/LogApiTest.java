package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LogApiTest extends IntegrationTest {

    private String viewer;

    @BeforeEach
    void sendLogs() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        String key = createKey(admin, createService(admin, "commandes"));

        Instant now = Instant.now().minusSeconds(60);
        var events = new ArrayList<String>();
        for (int i = 0; i < 30; i++) {
            events.add(event(
                    "log", now.plusSeconds(i), "\"level\": \"INFO\", \"message\": \"Order %d created\"".formatted(i)));
        }
        events.add(
                event("log", now, "\"level\": \"ERROR\", \"message\": \"Payment timeout\", \"requestId\": \"req-42\""));
        events.add(event("log", now, "\"level\": \"WARN\", \"message\": \"Stock at 100% for product_7\""));
        ingest(key, events).andExpect(status().isAccepted());

        viewer = login(createUser(Role.VIEWER));
    }

    @Test
    void filtersByLevel() throws Exception {
        mvc.perform(get("/api/logs").param("level", "error").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].message").value("Payment timeout"))
                .andExpect(jsonPath("$.items[0].serviceName").value("commandes"));
    }

    @Test
    void searchesMessageTextCaseInsensitively() throws Exception {
        mvc.perform(get("/api/logs").param("q", "PAYMENT").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void likeWildcardsInTheSearchAreTakenLiterally() throws Exception {
        mvc.perform(get("/api/logs").param("q", "100%").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/logs").param("q", "_").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void findsLogsByRequestId() throws Exception {
        mvc.perform(get("/api/logs").param("requestId", "req-42").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].level").value("ERROR"));
    }

    @Test
    void paginatesNewestFirst() throws Exception {
        mvc.perform(get("/api/logs").param("size", "10").param("page", "1").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.total").value(32))
                .andExpect(jsonPath("$.items.length()").value(10))
                .andExpect(jsonPath("$.page").value(1));
        mvc.perform(get("/api/logs").param("size", "1").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.items[0].message").value("Order 29 created"));
    }

    @Test
    void returnsOneLogInDetailOr404() throws Exception {
        mvc.perform(get("/api/logs/1").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventId").isNotEmpty());
        mvc.perform(get("/api/logs/999999").header(AUTHORIZATION, viewer)).andExpect(status().isNotFound());
    }

    @Test
    void rejectsInvalidParameters() throws Exception {
        mvc.perform(get("/api/logs").param("level", "LOUD").header(AUTHORIZATION, viewer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/logs").param("size", "1000").header(AUTHORIZATION, viewer))
                .andExpect(status().isBadRequest());
    }
}
