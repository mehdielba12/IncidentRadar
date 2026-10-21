package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import com.incidentradar.api.report.WeeklyReportBuilder;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

/** Weekly reports: preview, generation once, email, settings and isolation. */
@TestPropertySource(properties = {"spring.mail.host=127.0.0.1", "spring.mail.port=3025"})
class ReportApiTest extends IntegrationTest {

    @RegisterExtension
    static final GreenMailExtension MAIL = new GreenMailExtension(ServerSetupTest.SMTP)
            .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication());

    private final LocalDate week = WeeklyReportBuilder.lastWeek(Instant.now());
    private User adminUser;
    private String admin;
    private long service;

    private Timestamp at(int day, int hour) {
        return Timestamp.from(week.plusDays(day).atTime(hour, 0).toInstant(ZoneOffset.UTC));
    }

    private long incident(String rule, String severity, Timestamp detected, Timestamp resolved) {
        return jdbc.queryForObject(
                """
                INSERT INTO incidents (service_id, rule_id, title, severity, status, first_detected_at, last_detected_at,
                                       trigger_values, resolved_at)
                SELECT ?, id, 'Erreurs sur paiements', ?, ?, ?, ?, '{}', ? FROM alert_rules
                WHERE organization_id = 1 AND type = ? RETURNING id
                """,
                Long.class,
                service,
                severity,
                resolved == null ? "OPEN" : "RESOLVED",
                detected,
                detected,
                resolved,
                rule);
    }

    @BeforeEach
    void lastWeek() throws Exception {
        adminUser = createUser(Role.ADMIN);
        admin = login(adminUser);
        service = createService(admin, "paiements");
        long first = incident("HIGH_ERROR_RATE", "CRITICAL", at(1, 10), at(1, 11));
        incident("HIGH_LATENCY", "WARNING", at(3, 9), null);
        incident(
                "ANOMALY",
                "WARNING",
                Timestamp.from(week.minusDays(3).atStartOfDay().toInstant(ZoneOffset.UTC)),
                null); // week before
        jdbc.update(
                "INSERT INTO incident_events (incident_id, type, payload, created_at) VALUES (?, 'ASSIGNED', '{}', ?)",
                first,
                Timestamp.from(at(1, 10).toInstant().plusSeconds(600)));
        jdbc.update("""
                INSERT INTO error_groups (service_id, fingerprint, title, occurrences, first_seen, last_seen, sample_message)
                VALUES (?, 'f', 'NullPointerException : cart is null', 3, ?, ?, 'x')
                """, service, at(2, 8), at(2, 9));
        MAIL.purgeEmailFromAllMailboxes();
    }

    @Test
    void aWeekIsPreviewedThenGeneratedOnceAndEmailed() throws Exception {
        String viewer = login(createUser(Role.VIEWER));
        mvc.perform(get("/api/reports").header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.lastWeek").value(week.toString()))
                .andExpect(jsonPath("$.reports.length()").value(0));

        mvc.perform(get("/api/reports/" + week).header(AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.preview").value(true))
                .andExpect(jsonPath("$.data.incidents.opened").value(2))
                .andExpect(jsonPath("$.data.incidents.critical").value(1))
                .andExpect(jsonPath("$.data.incidents.stillOpen").value(1))
                .andExpect(jsonPath("$.data.incidents.mttrSeconds").value(3600.0))
                .andExpect(jsonPath("$.data.incidents.mttaSeconds").value(600.0))
                .andExpect(jsonPath("$.data.previous.opened").value(1))
                .andExpect(jsonPath("$.data.perDay.length()").value(7))
                .andExpect(jsonPath("$.data.topServices[0].name").value("paiements"))
                .andExpect(jsonPath("$.data.errors.newGroups").value(1))
                .andExpect(jsonPath("$.summary")
                        .value(org.hamcrest.Matchers.containsString("2 incidents dont 1 critique")));

        mvc.perform(post("/api/reports/" + week + "/send").header(AUTHORIZATION, viewer))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/reports/" + week + "/send").header(AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recipients[0]").value(adminUser.getEmail()))
                .andExpect(jsonPath("$.report.preview").value(false))
                .andExpect(jsonPath("$.report.sentAt").exists());

        var messages = MAIL.getReceivedMessages();
        assertThat(messages).hasSize(1);
        assertThat(messages[0].getSubject())
                .contains(
                        "semaine du " + String.format("%02d/%02d", week.getDayOfMonth(), week.getMonthValue()),
                        "2 incidents");
        assertThat(com.icegreen.greenmail.util.GreenMailUtil.getBody(messages[0]))
                .contains("/reports/" + week);

        // Stored once: the figures do not change any more.
        incident("SILENT_SERVICE", "CRITICAL", at(4, 10), null);
        mvc.perform(get("/api/reports/" + week).header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.preview").value(false))
                .andExpect(jsonPath("$.data.incidents.opened").value(2));
        mvc.perform(get("/api/reports").header(AUTHORIZATION, viewer))
                .andExpect(jsonPath("$.reports.length()").value(1));
    }

    @Test
    void weeksAreValidatedAndReportsCanBeTurnedOff() throws Exception {
        mvc.perform(get("/api/reports/" + week.plusDays(1)).header(AUTHORIZATION, admin))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/reports/" + week.plusWeeks(1)).header(AUTHORIZATION, admin))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/reports/settings")
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": false}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/reports").header(AUTHORIZATION, admin))
                .andExpect(jsonPath("$.enabled").value(false));
        jdbc.update("UPDATE organizations SET weekly_report_enabled = TRUE");
    }

    @Test
    void anotherOrganizationGetsOnlyItsOwnFigures() throws Exception {
        String body = mvc.perform(post("/api/auth/signup")
                        .header("X-Requested-With", "IncidentRadar")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName": "Other", "fullName": "O", "email": "o@other.test", "password": "%s"}
                                """.formatted(PASSWORD)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String other = "Bearer " + com.jayway.jsonpath.JsonPath.read(body, "$.accessToken");
        mvc.perform(get("/api/reports/" + week).header(AUTHORIZATION, other))
                .andExpect(jsonPath("$.data.organizationName").value("Other"))
                .andExpect(jsonPath("$.data.incidents.opened").value(0))
                .andExpect(jsonPath("$.data.topServices.length()").value(0));
    }
}
