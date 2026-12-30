package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.api.demo.DemoMaintenance;
import com.incidentradar.api.demo.DemoScenario;
import com.incidentradar.api.demo.FailureInjector;
import com.incidentradar.common.user.Role;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(properties = "incidentradar.demo.enabled=true")
@Import(AssistantApiTest.FakeConfig.class)
class DemoApiTest extends IntegrationTest {

    private static final String START_ERRORS = "{\"scenario\": \"ERRORS\"}";

    @MockitoBean
    FailureInjector injector;

    @Autowired
    DemoMaintenance maintenance;

    @BeforeEach
    void visitorAccount() {
        reset(injector);
        maintenance.run(null); // the database is emptied before each test
    }

    private String visitorSession() throws Exception {
        String body = mvc.perform(post("/api/demo/session").header("X-Requested-With", "IncidentRadar"))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("HttpOnly")))
                .andReturn()
                .getResponse()
                .getContentAsString();
        return "Bearer "
                + JsonMapper.builder().build().readTree(body).get("accessToken").asString();
    }

    private org.springframework.test.web.servlet.ResultActions start(String session) throws Exception {
        return mvc.perform(post("/api/demo/failures")
                .header(AUTHORIZATION, session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(START_ERRORS));
    }

    @Test
    void aVisitorGetsAReadOnlySessionWithoutAnAccount() throws Exception {
        mvc.perform(get("/api/demo"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
        String visitor = visitorSession();
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, visitor))
                .andExpect(jsonPath("$.role").value("VIEWER"));
        mvc.perform(get("/api/users").header(AUTHORIZATION, visitor)).andExpect(status().isForbidden());
    }

    @Test
    void oneVisitorNeitherSignsOutNorRenamesTheOthers() throws Exception {
        String first = visitorSession();
        String second = visitorSession();
        mvc.perform(post("/api/auth/logout").header(AUTHORIZATION, first)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, second)).andExpect(status().isOk());

        mvc.perform(patch("/api/auth/me")
                        .header(AUTHORIZATION, second)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\": \"Someone else\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/auth/me")
                        .header(AUTHORIZATION, second)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"theme\": \"dark\"}"))
                .andExpect(status().isOk());
        assertThat(users.findByEmail("visiteur@demo.incidentradar")
                        .orElseThrow()
                        .getTheme())
                .isNull();
    }

    @Test
    void aVisitorCannotSpendTheAssistantsBudgetAlone() throws Exception {
        String visitor = visitorSession();
        for (int i = 0; i < 5; i++) {
            ask(visitor).andExpect(status().isOk());
        }
        ask(visitor).andExpect(status().isTooManyRequests());
    }

    private org.springframework.test.web.servlet.ResultActions ask(String session) throws Exception {
        return mvc.perform(post("/api/assistant/chat")
                .header(AUTHORIZATION, session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"messages\": [{\"role\": \"user\", \"text\": \"Bonjour\"}]}"));
    }

    @Test
    void anotherSiteCannotOpenAVisitorSessionInTheBrowser() throws Exception {
        mvc.perform(post("/api/demo/session")).andExpect(status().isForbidden());
    }

    @Test
    void oneFailureAtATimeThenAPause() throws Exception {
        String visitor = visitorSession();
        start(visitor)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scenario").value("ERRORS"));
        verify(injector).start(eq(DemoScenario.ERRORS), eq(Duration.ofMinutes(2)));

        // Another visitor, or the same one, has to wait for the end of the failure plus the pause.
        String other = login(createUser(Role.VIEWER));
        start(other).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        mvc.perform(get("/api/demo"))
                .andExpect(jsonPath("$.current.scenario").value("ERRORS"))
                .andExpect(jsonPath("$.runsLastDay").value(1));
    }

    @Test
    void anUnreachableDemoServiceLeavesTheDemoAvailable() throws Exception {
        doThrow(new ResourceAccessException("connection refused"))
                .when(injector)
                .start(any(), any());
        String visitor = visitorSession();
        start(visitor).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/demo")).andExpect(jsonPath("$.current").isEmpty());
    }

    @Test
    void anUnknownScenarioIsRejected() throws Exception {
        mvc.perform(post("/api/demo/failures")
                        .header(AUTHORIZATION, visitorSession())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\": \"DROP_DATABASE\"}"))
                .andExpect(status().isBadRequest());
        verify(injector, never()).start(any(), any());
    }

    @Test
    void finishedDemoIncidentsAreResolvedAutomatically() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long catalogue = createService(admin, "catalogue");
        long other = createService(admin, "paiements");
        long finished = incident(catalogue, "HIGH_ERROR_RATE", false, "10 minutes");
        long ongoing = incident(catalogue, "HIGH_LATENCY", true, "10 minutes");
        long recent = incident(catalogue, "SILENT_SERVICE", false, "1 minute");
        long notDemo = incident(other, "HIGH_ERROR_RATE", false, "10 minutes");

        maintenance.resolveFinishedIncidents();

        assertThat(statusOf(finished)).isEqualTo("RESOLVED");
        assertThat(statusOf(ongoing)).isEqualTo("OPEN");
        assertThat(statusOf(recent)).isEqualTo("OPEN");
        assertThat(statusOf(notDemo)).isEqualTo("OPEN");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM notification_outbox WHERE incident_id = ? AND kind = 'RESOLVED'",
                        Long.class,
                        finished))
                .isEqualTo(1);
        maintenance.resolveFinishedIncidents(); // nothing left to do: no second history entry
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM incident_events WHERE incident_id = ? AND type = 'STATUS_CHANGED'",
                        Long.class,
                        finished))
                .isEqualTo(1);
    }

    private long incident(long serviceId, String ruleType, boolean active, String lastDetectedAgo) {
        return jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                       condition_active, trigger_values)
                SELECT ?, id, 'Demo', severity, now() - interval '20 minutes', now() - CAST(? AS interval), ?, '{}'
                FROM alert_rules WHERE type = ?
                RETURNING id
                """, Long.class, serviceId, lastDetectedAgo, active, ruleType);
    }

    private String statusOf(long incidentId) {
        return jdbc.queryForObject("SELECT status FROM incidents WHERE id = ?", String.class, incidentId);
    }
}
