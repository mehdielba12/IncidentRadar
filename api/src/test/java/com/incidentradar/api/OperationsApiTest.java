package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import com.jayway.jsonpath.JsonPath;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** Silences, on-call, the public status page, traces, runbooks and Slack buttons. */
class OperationsApiTest extends IntegrationTest {

    private String json(
            String admin,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            String body)
            throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private String otherOrganization() throws Exception {
        String body = mvc.perform(post("/api/auth/signup")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "Other", "fullName": "O", "email": "o@other.test", "password": "%s"}
                                """.formatted(PASSWORD)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    private long openIncident(long serviceId) {
        return jdbc.queryForObject("""
                INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at, trigger_values)
                SELECT ?, id, 'x', 'CRITICAL', now(), now(), '{}' FROM alert_rules
                WHERE organization_id = 1 AND type = 'HIGH_ERROR_RATE' RETURNING id
                """, Long.class, serviceId);
    }

    // --- silences ------------------------------------------------------------------------------------

    @Test
    void silencesAreCreatedEndedAndKeptWithinTheOrganization() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "catalogue");
        String created = json(admin, post("/api/silences"), """
                {"serviceId": %d, "ruleType": "HIGH_LATENCY", "durationMinutes": 60, "reason": "Déploiement 2.0"}
                """.formatted(service));
        assertThat((String) JsonPath.read(created, "$.state")).isEqualTo("ACTIVE");
        assertThat((String) JsonPath.read(created, "$.serviceName")).isEqualTo("catalogue");
        long id = ((Number) JsonPath.read(created, "$.id")).longValue();

        String other = otherOrganization();
        mvc.perform(get("/api/silences").header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(delete("/api/silences/{id}", id).header(AUTHORIZATION, other))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/silences")
                        .header(AUTHORIZATION, other)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serviceId\": %d, \"durationMinutes\": 60}".formatted(service)))
                .andExpect(status().isNotFound());
        String viewer = login(createUser(Role.VIEWER));
        mvc.perform(post("/api/silences")
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"durationMinutes\": 60}"))
                .andExpect(status().isForbidden());

        mvc.perform(delete("/api/silences/{id}", id).header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("CANCELLED"));
        mvc.perform(get("/api/silences").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$[0].state").value("CANCELLED"));
        mvc.perform(post("/api/silences")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"durationMinutes\": 1}"))
                .andExpect(status().isBadRequest());
    }

    // --- on-call ---------------------------------------------------------------------------------------

    @Test
    void theRotationListsWhoIsOnCallAndOnlyTakesDevelopersAndAdministrators() throws Exception {
        var admin = createUser(Role.ADMIN);
        var dev = createUser(Role.DEVELOPER);
        var viewer = createUser(Role.VIEWER);
        String token = login(admin);
        Instant anchor = Instant.now().minusSeconds(3600);

        mvc.perform(get("/api/oncall").header(AUTHORIZATION, token))
                .andExpect(jsonPath("$.members.length()").value(0))
                .andExpect(jsonPath("$.current").doesNotExist());
        String body = json(token, put("/api/oncall"), """
                {"rotationDays": 7, "anchor": "%s", "escalationEnabled": true, "escalationMinutes": 10,
                 "memberIds": [%d, %d]}
                """.formatted(anchor, dev.getId(), admin.getId()));
        assertThat((Integer) JsonPath.read(body, "$.members.length()")).isEqualTo(2);
        assertThat((String) JsonPath.read(body, "$.current.fullName")).isEqualTo("DEVELOPER");
        assertThat((String) JsonPath.read(body, "$.upcoming[1].fullName")).isEqualTo("ADMIN");
        assertThat((Boolean) JsonPath.read(body, "$.escalationEnabled")).isTrue();

        mvc.perform(put("/api/oncall")
                        .header(AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rotationDays": 7, "anchor": "%s", "escalationEnabled": false, "escalationMinutes": 10,
                                 "memberIds": [%d]}
                                """.formatted(anchor, viewer.getId())))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/oncall")
                        .header(AUTHORIZATION, otherOrganization())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rotationDays": 7, "anchor": "%s", "escalationEnabled": false, "escalationMinutes": 10,
                                 "memberIds": [%d]}
                                """.formatted(anchor, dev.getId())))
                .andExpect(status().isBadRequest());
    }

    // --- status page -----------------------------------------------------------------------------------

    @Test
    void theStatusPageIsPublicOnceEnabledAndShowsServicesAndIncidents() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "catalogue");
        createService(admin, "commandes");
        openIncident(service);
        jdbc.update(
                "INSERT INTO request_minutes (service_id, minute, requests, errors) VALUES (?, date_trunc('minute', now()), 100, 5)",
                service);

        mvc.perform(get("/api/status/acme")).andExpect(status().isNotFound());
        json(admin, put("/api/organization/status-page"), "{\"enabled\": true, \"slug\": \"acme\"}");
        mvc.perform(put("/api/organization/status-page")
                        .header(AUTHORIZATION, otherOrganization())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": true, \"slug\": \"acme\"}"))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/status/acme"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.organizationName").value("IncidentRadar"))
                .andExpect(jsonPath("$.status").value("OUTAGE"))
                .andExpect(jsonPath("$.services[0].name").value("catalogue"))
                .andExpect(jsonPath("$.services[0].status").value("OUTAGE"))
                .andExpect(jsonPath("$.services[0].availability").value(0.95))
                .andExpect(jsonPath("$.services[0].days.length()").value(30))
                .andExpect(jsonPath("$.services[1].status").value("OPERATIONAL"))
                .andExpect(jsonPath("$.incidents[0].ruleType").value("HIGH_ERROR_RATE"));

        // Planned work on catalogue: announced as maintenance, not as an outage.
        json(admin, post("/api/silences"), "{\"serviceId\": " + service + ", \"durationMinutes\": 60}");
        mvc.perform(get("/api/status/acme"))
                .andExpect(jsonPath("$.status").value("MAINTENANCE"))
                .andExpect(jsonPath("$.services[0].status").value("MAINTENANCE"));

        json(admin, put("/api/organization/status-page"), "{\"enabled\": false, \"slug\": \"acme\"}");
        mvc.perform(get("/api/status/acme")).andExpect(status().isNotFound());
    }

    // --- traces ----------------------------------------------------------------------------------------

    @Test
    void aTraceNestsEachServiceUnderTheOneThatCalledIt() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long gateway = createService(admin, "gateway");
        long orders = createService(admin, "commandes");
        long catalogue = createService(admin, "catalogue");
        Instant end = Instant.now().minusSeconds(5);
        ingest(
                createKey(admin, gateway),
                List.of(event(
                        "request",
                        end,
                        "\"route\": \"/checkout\", \"status\": 502, \"durationMs\": 900, \"requestId\": \"r-1\"")));
        ingest(
                createKey(admin, orders),
                List.of(
                        event(
                                "request",
                                end.minusMillis(50),
                                "\"route\": \"/orders\", \"status\": 500, \"durationMs\": 600, \"requestId\": \"r-1\""),
                        event(
                                "log",
                                end.minusMillis(60),
                                "\"level\": \"ERROR\", \"message\": \"catalogue failed\", \"requestId\": \"r-1\"")));
        ingest(
                createKey(admin, catalogue),
                List.of(event(
                        "request",
                        end.minusMillis(100),
                        "\"route\": \"/products\", \"status\": 500, \"durationMs\": 300, \"requestId\": \"r-1\"")));

        mvc.perform(get("/api/traces").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$[0].requestId").value("r-1"))
                .andExpect(jsonPath("$[0].spans").value(3))
                .andExpect(jsonPath("$[0].errors").value(3))
                .andExpect(jsonPath("$[0].rootService").value("gateway"));
        String trace = mvc.perform(get("/api/traces/r-1").header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat((List<String>) JsonPath.read(trace, "$.spans[*].serviceName"))
                .containsExactly("gateway", "commandes", "catalogue");
        assertThat((List<Integer>) JsonPath.read(trace, "$.spans[*].depth")).containsExactly(0, 1, 2);
        assertThat((Integer) JsonPath.read(trace, "$.durationMs")).isEqualTo(900);
        assertThat((String) JsonPath.read(trace, "$.logs[0].message")).isEqualTo("catalogue failed");

        mvc.perform(get("/api/traces/r-1").header(AUTHORIZATION, otherOrganization()))
                .andExpect(status().isNotFound());
    }

    // --- runbooks --------------------------------------------------------------------------------------

    @Test
    void runbookStepsAreCheckedInTheIncidentHistory() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "catalogue");
        long rule = jdbc.queryForObject(
                "SELECT id FROM alert_rules WHERE organization_id = 1 AND type = 'HIGH_ERROR_RATE'", Long.class);
        mvc.perform(put("/api/rules/{id}", rule)
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"threshold": 0.05, "windowSeconds": 120, "minRequests": 20, "severity": "CRITICAL",
                                 "enabled": true, "runbook": "Vérifier le dernier déploiement\\n\\nRedémarrer le service"}
                                """))
                .andExpect(jsonPath("$.runbook").value("Vérifier le dernier déploiement\n\nRedémarrer le service"));
        long incident = openIncident(service);

        mvc.perform(post("/api/incidents/{id}/runbook", incident)
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"step\": 1, \"done\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events[0].type").value("RUNBOOK_STEP"))
                .andExpect(jsonPath("$.events[0].payload.text").value("Redémarrer le service"));
        mvc.perform(post("/api/incidents/{id}/runbook", incident)
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"step\": 2, \"done\": true}"))
                .andExpect(status().isBadRequest());
        String viewer = login(createUser(Role.VIEWER));
        mvc.perform(post("/api/incidents/{id}/runbook", incident)
                        .header(AUTHORIZATION, viewer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"step\": 0, \"done\": true}"))
                .andExpect(status().isForbidden());
    }

    // --- Slack -----------------------------------------------------------------------------------------

    private static String sign(String secret, String timestamp, String body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "v0="
                + HexFormat.of()
                        .formatHex(mac.doFinal(("v0:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8)));
    }

    private ResultActions slack(String action, String value, String secret, long timestamp) throws Exception {
        String payload = """
                {"type": "block_actions", "user": {"username": "nadia"}, "actions": [{"action_id": "%s", "value": "%s"}]}
                """.formatted(action, value);
        // Encoded as Slack does (%20 for spaces), not as Spring would re-encode it: the signature covers the raw bytes.
        String body =
                "payload=" + URLEncoder.encode(payload, StandardCharsets.UTF_8).replace("+", "%20");
        String ts = String.valueOf(timestamp);
        return mvc.perform(post("/api/integrations/slack/actions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header("X-Slack-Request-Timestamp", ts)
                .header("X-Slack-Signature", sign(secret, ts, body))
                .content(body));
    }

    @Test
    void slackButtonsActOnlyWithTheOrganizationsSignature() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        long service = createService(admin, "catalogue");
        long incident = openIncident(service);
        long now = Instant.now().getEpochSecond();
        String value = "1:" + incident;

        // Not configured yet: refused.
        slack("incidentradar_take", value, "s3cret", now).andExpect(status().isForbidden());
        json(admin, put("/api/organization/notifications"), "{\"slackSigningSecret\": \"s3cret\"}");
        mvc.perform(get("/api/organization/notifications").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.slackSigningSecretSet").value(true));

        slack("incidentradar_take", value, "wrong", now).andExpect(status().isForbidden());
        slack("incidentradar_take", value, "s3cret", now - 600).andExpect(status().isForbidden());
        slack("incidentradar_take", "1:999999", "s3cret", now).andExpect(status().isForbidden());

        slack("incidentradar_take", value, "s3cret", now)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value("👀 Incident #" + incident + " pris en charge par @nadia"));
        slack("incidentradar_resolve", value, "s3cret", now).andExpect(status().isOk());
        mvc.perform(get("/api/incidents/{id}", incident).header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.incident.status").value("RESOLVED"))
                .andExpect(jsonPath("$.events[1].payload.slackUser").value("nadia"));
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM notification_outbox WHERE incident_id = ? AND kind = 'RESOLVED'",
                        Long.class,
                        incident))
                .isEqualTo(1);
    }
}
