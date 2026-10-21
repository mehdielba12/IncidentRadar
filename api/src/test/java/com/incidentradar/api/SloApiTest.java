package com.incidentradar.api;

import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * Paiements aims at 99 % over 28 days: its 1 % budget allows 20 failures out of the 2 000 requests of the
 * window; it had 10, so half the budget is left. In the last hour it failed 5 % of its requests: burning
 * the budget five times faster than sustainable.
 */
class SloApiTest extends IntegrationTest {

    private String admin;
    private String viewer;
    private long paiements;
    private long recherche;

    @BeforeEach
    void serviceWithAnObjective() throws Exception {
        admin = login(createUser(Role.ADMIN));
        viewer = login(createUser(Role.VIEWER));
        paiements = createService(admin, "paiements");
        recherche = createService(admin, "recherche");
        setSlo(admin, paiements, "{\"objective\": 0.99, \"windowDays\": 28}").andExpect(status().isNoContent());

        // Rolled up by the worker: 10 days ago, yesterday, and 40 days ago (outside the window).
        rollup(paiements, "10 days", 1000, 5);
        rollup(paiements, "1 day", 1000, 5);
        rollup(paiements, "40 days", 1000, 900);

        var lastHour = new ArrayList<String>();
        for (int i = 0; i < 100; i++) {
            lastHour.add(event(
                    "request",
                    Instant.now().minusSeconds(600 + i),
                    "\"route\": \"/pay\", \"status\": " + (i < 5 ? 503 : 200) + ", \"durationMs\": 30"));
        }
        ingest(createKey(admin, paiements), lastHour).andExpect(status().isAccepted());
    }

    private void rollup(long serviceId, String ago, int requests, int errors) {
        jdbc.update(
                "INSERT INTO request_minutes (service_id, minute, requests, errors)"
                        + " VALUES (?, date_trunc('minute', now() - CAST(? AS interval)), ?, ?)",
                serviceId,
                ago,
                requests,
                errors);
    }

    private org.springframework.test.web.servlet.ResultActions setSlo(String token, long serviceId, String body)
            throws Exception {
        return mvc.perform(put("/api/slos/{id}", serviceId)
                .header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void theRemainingBudgetAndTheBurnRateAreComputed() throws Exception {
        mvc.perform(get("/api/slos").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].serviceName").value("paiements"))
                .andExpect(jsonPath("$[0].objective").value(0.99))
                .andExpect(jsonPath("$[0].requests").value(2000))
                .andExpect(jsonPath("$[0].errors").value(10))
                .andExpect(jsonPath("$[0].availability").value(closeTo(0.995, 1e-9)))
                .andExpect(jsonPath("$[0].budgetRemaining").value(closeTo(0.5, 1e-9)))
                .andExpect(jsonPath("$[0].burnRateLastHour").value(closeTo(5.0, 1e-9)))
                // Services without an objective are listed last, without a budget.
                .andExpect(jsonPath("$[1].serviceName").value("recherche"))
                .andExpect(jsonPath("$[1].objective").value(nullValue()))
                .andExpect(jsonPath("$[1].budgetRemaining").value(nullValue()));
    }

    @Test
    void theBudgetHistoryEndsOnTheCurrentRemainingBudget() throws Exception {
        mvc.perform(get("/api/slos/{id}/budget", paiements).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(112))) // every 6 hours over 28 days
                .andExpect(jsonPath("$[0].budgetRemaining").value(nullValue())) // no request yet
                .andExpect(jsonPath("$[111].budgetRemaining").value(closeTo(0.5, 1e-9)));
        mvc.perform(get("/api/slos/{id}/budget", recherche).header(AUTHORIZATION, viewer))
                .andExpect(status().isNotFound());
    }

    @Test
    void onlyAnAdministratorSetsAValidObjective() throws Exception {
        setSlo(viewer, recherche, "{\"objective\": 0.99, \"windowDays\": 28}").andExpect(status().isForbidden());
        setSlo(admin, recherche, "{\"objective\": 1, \"windowDays\": 28}").andExpect(status().isBadRequest());
        setSlo(admin, recherche, "{\"objective\": 0.999, \"windowDays\": 60}").andExpect(status().isBadRequest());
        setSlo(admin, 999_999, "{\"objective\": 0.99, \"windowDays\": 7}").andExpect(status().isNotFound());

        setSlo(admin, recherche, "{\"objective\": 0.999, \"windowDays\": 7}").andExpect(status().isNoContent());
        mvc.perform(get("/api/slos").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$[1].objective").value(0.999))
                .andExpect(jsonPath("$[1].windowDays").value(7));
        mvc.perform(delete("/api/slos/{id}", recherche).header(AUTHORIZATION, admin))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/slos/{id}", recherche).header(AUTHORIZATION, admin))
                .andExpect(status().isNotFound());
    }
}
