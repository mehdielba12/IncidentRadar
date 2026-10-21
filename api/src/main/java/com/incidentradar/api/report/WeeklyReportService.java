package com.incidentradar.api.report;

import com.incidentradar.api.ai.AnalysisModel.AnalysisUnavailableException;
import com.incidentradar.api.ai.AssistantModel;
import com.incidentradar.api.ai.AssistantModel.Turn;
import jakarta.mail.MessagingException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * Weekly reports: built on Monday morning for the week before, stored once per organization (the first API instance
 * to insert the row sends it; the others skip), summarised by the assistant model when configured, and emailed to
 * the organization's notification recipients (else its administrators).
 */
@Service
public class WeeklyReportService {

    private static final Logger log = LoggerFactory.getLogger(WeeklyReportService.class);

    static final String SUMMARY_PROMPT = """
            You write the summary at the top of a weekly reliability report for an engineering team, in French.
            From the figures given (JSON), write 3 to 5 short sentences: how the week went compared with the previous
            one, what stood out (the most affected service, the longest incident, new or regressed errors, a service
            objective or uptime check in trouble), and one concrete point to look at this week. Use only the figures
            given; do not invent causes. Plain text, no title, no list, no Markdown.
            """;

    public record StoredReport(
            LocalDate weekStart,
            Instant generatedAt,
            Instant sentAt,
            String recipients,
            String summary,
            String summaryModel,
            WeeklyReport data,
            boolean preview) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final WeeklyReportBuilder builder;
    private final ObjectProvider<AssistantModel> models;
    private final ObjectProvider<JavaMailSender> mail;
    private final JsonMapper json;
    private final String smtpHost;
    private final String mailFrom;
    private final String publicUrl;

    public WeeklyReportService(
            NamedParameterJdbcTemplate jdbc,
            WeeklyReportBuilder builder,
            ObjectProvider<AssistantModel> models,
            ObjectProvider<JavaMailSender> mail,
            JsonMapper json,
            @Value("${spring.mail.host:}") String smtpHost,
            @Value("${incidentradar.mail.from:incidentradar@localhost}") String mailFrom,
            @Value("${incidentradar.sso.public-url:http://localhost:3000}") String publicUrl) {
        this.jdbc = jdbc;
        this.builder = builder;
        this.models = models;
        this.mail = mail;
        this.json = json;
        this.smtpHost = smtpHost;
        this.mailFrom = mailFrom;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
    }

    /** Monday 07:00 UTC: last week's report for every organization that wants one. */
    @Scheduled(cron = "${incidentradar.reports.cron:0 0 7 * * MON}", zone = "UTC")
    public void weekly() {
        LocalDate week = WeeklyReportBuilder.lastWeek(Instant.now());
        var organizations = jdbc.queryForList(
                "SELECT id FROM organizations WHERE weekly_report_enabled", new MapSqlParameterSource(), Long.class);
        for (long organizationId : organizations) {
            try {
                if (find(organizationId, week).isEmpty()) {
                    var stored = generate(organizationId, week, Instant.now());
                    send(organizationId, stored, false);
                }
            } catch (RuntimeException e) {
                log.error("Weekly report of organization {} failed", organizationId, e);
            }
        }
    }

    public List<StoredReport> list(long organizationId) {
        return jdbc.query(
                SELECT + " WHERE organization_id = :org ORDER BY week_start DESC LIMIT 26",
                new MapSqlParameterSource("org", organizationId),
                (rs, n) -> stored(rs));
    }

    public Optional<StoredReport> find(long organizationId, LocalDate weekStart) {
        return jdbc
                .query(
                        SELECT + " WHERE organization_id = :org AND week_start = :week",
                        new MapSqlParameterSource("org", organizationId).addValue("week", Date.valueOf(weekStart)),
                        (rs, n) -> stored(rs))
                .stream()
                .findFirst();
    }

    /** The figures of a week not stored yet, without AI summary and without storing anything. */
    public StoredReport preview(long organizationId, LocalDate weekStart, Instant now) {
        var report = builder.build(organizationId, organizationName(organizationId), weekStart, now);
        return new StoredReport(weekStart, null, null, "", plainSummary(report), null, report, true);
    }

    /** Builds, summarises and stores the report of that week; returns the stored one if it already exists. */
    public StoredReport generate(long organizationId, LocalDate weekStart, Instant now) {
        var existing = find(organizationId, weekStart);
        if (existing.isPresent()) {
            return existing.get();
        }
        var report = builder.build(organizationId, organizationName(organizationId), weekStart, now);
        String summary = plainSummary(report);
        String model = null;
        AssistantModel assistant = models.getIfAvailable();
        if (assistant != null) {
            try {
                summary = assistant
                        .reply(
                                SUMMARY_PROMPT,
                                List.of(new Turn("user", json.writeValueAsString(report))),
                                List.of(),
                                (name, input) -> "{\"error\": \"No tool here\"}")
                        .text()
                        .strip();
                model = assistant.name();
            } catch (AnalysisUnavailableException e) {
                log.warn("Weekly report summary without AI: {}", e.getMessage());
            }
        }
        jdbc.update(
                """
                INSERT INTO weekly_reports (organization_id, week_start, summary, summary_model, data)
                VALUES (:org, :week, :summary, :model, CAST(:data AS jsonb))
                ON CONFLICT (organization_id, week_start) DO NOTHING
                """,
                new MapSqlParameterSource("org", organizationId)
                        .addValue("week", Date.valueOf(weekStart))
                        .addValue("summary", summary)
                        .addValue("model", model)
                        .addValue("data", json.writeValueAsString(report)));
        return find(organizationId, weekStart).orElseThrow();
    }

    /**
     * Emails a stored report. Recipients: the organization's notification emails, else its active administrators.
     *
     * @return the recipients, empty when nothing could be sent (no SMTP, nobody to send to, mail error)
     */
    public List<String> send(long organizationId, StoredReport report, boolean again) {
        var recipients = recipients(organizationId);
        JavaMailSender sender = mail.getIfAvailable();
        if (recipients.isEmpty() || sender == null || !StringUtils.hasText(smtpHost)) {
            return List.of();
        }
        var key = new MapSqlParameterSource("org", organizationId).addValue("week", Date.valueOf(report.weekStart()));
        // Claimed before sending, so two API instances never both send the scheduled report.
        int claimed = jdbc.update(
                "UPDATE weekly_reports SET sent_at = now() WHERE organization_id = :org AND week_start = :week"
                        + (again ? "" : " AND sent_at IS NULL"),
                key);
        if (claimed == 0) {
            return List.of();
        }
        try {
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(mailFrom);
            helper.setTo(recipients.toArray(String[]::new));
            helper.setSubject(ReportMail.subject(report.data()));
            String link = publicUrl + "/reports/" + report.weekStart();
            helper.setText(
                    ReportMail.text(report.data(), report.summary(), link),
                    ReportMail.html(report.data(), report.summary(), link, publicUrl));
            sender.send(message);
        } catch (MessagingException | MailException e) {
            log.warn("Weekly report email of organization {} failed: {}", organizationId, e.getMessage());
            jdbc.update(
                    "UPDATE weekly_reports SET sent_at = CAST(:previous AS timestamptz) WHERE organization_id = :org AND week_start = :week",
                    key.addValue("previous", report.sentAt() == null ? null : Timestamp.from(report.sentAt())));
            return List.of();
        }
        jdbc.update(
                "UPDATE weekly_reports SET recipients = :to WHERE organization_id = :org AND week_start = :week",
                key.addValue("to", String.join(", ", recipients)));
        return recipients;
    }

    public void setEnabled(long organizationId, boolean enabled) {
        jdbc.update(
                "UPDATE organizations SET weekly_report_enabled = :enabled WHERE id = :org",
                new MapSqlParameterSource("org", organizationId).addValue("enabled", enabled));
    }

    public boolean enabled(long organizationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT weekly_report_enabled FROM organizations WHERE id = :org",
                new MapSqlParameterSource("org", organizationId),
                Boolean.class));
    }

    List<String> recipients(long organizationId) {
        String configured = jdbc.queryForObject(
                "SELECT COALESCE(notify_emails, '') FROM organizations WHERE id = :org",
                new MapSqlParameterSource("org", organizationId),
                String.class);
        var emails = configured == null
                ? List.<String>of()
                : java.util.Arrays.stream(configured.split("[,;\\s]+"))
                        .map(String::strip)
                        .filter(s -> !s.isEmpty())
                        .toList();
        if (!emails.isEmpty()) {
            return emails;
        }
        return jdbc.queryForList(
                "SELECT email FROM users WHERE organization_id = :org AND role = 'ADMIN' AND active ORDER BY id",
                new MapSqlParameterSource("org", organizationId),
                String.class);
    }

    /** The summary without AI: the main figures in sentences. */
    static String plainSummary(WeeklyReport r) {
        var i = r.incidents();
        var p = r.previous();
        var out = new StringBuilder();
        out.append("Semaine du ")
                .append(ReportMail.day(r.weekStart()))
                .append(" au ")
                .append(ReportMail.day(r.weekEnd()))
                .append(" : ");
        if (i.opened() == 0) {
            out.append("aucun incident (").append(p.opened()).append(" la semaine précédente).");
        } else {
            out.append(i.opened()).append(i.opened() > 1 ? " incidents" : " incident");
            if (i.critical() > 0) {
                out.append(" dont ").append(i.critical()).append(i.critical() > 1 ? " critiques" : " critique");
            }
            out.append(", contre ").append(p.opened()).append(" la semaine précédente.");
        }
        if (i.mttaSeconds() != null || i.mttrSeconds() != null) {
            out.append(" Temps médian de prise en charge : ")
                    .append(ReportMail.duration(i.mttaSeconds()))
                    .append(" ; de résolution : ")
                    .append(ReportMail.duration(i.mttrSeconds()))
                    .append('.');
        }
        if (!r.topServices().isEmpty()) {
            var top = r.topServices().getFirst();
            out.append(" Service le plus touché : ")
                    .append(top.name())
                    .append(" (")
                    .append(top.count())
                    .append(top.count() > 1 ? " incidents)." : " incident).");
        }
        if (r.errors().newGroups() > 0) {
            out.append(' ')
                    .append(r.errors().newGroups())
                    .append(r.errors().newGroups() > 1 ? " nouvelles erreurs." : " nouvelle erreur.");
        }
        r.uptime().stream()
                .filter(u -> u.availability() != null && u.availability() < 0.999)
                .findFirst()
                .ifPresent(u -> out.append(" Vérification la moins disponible : ")
                        .append(u.name())
                        .append(" (")
                        .append(String.format(Locale.FRANCE, "%.2f %%", u.availability() * 100))
                        .append(")."));
        return out.toString();
    }

    private String organizationName(long organizationId) {
        return jdbc.queryForObject(
                "SELECT name FROM organizations WHERE id = :org",
                new MapSqlParameterSource("org", organizationId),
                String.class);
    }

    private static final String SELECT =
            "SELECT week_start, generated_at, sent_at, recipients, summary, summary_model, CAST(data AS TEXT) AS data"
                    + " FROM weekly_reports";

    private StoredReport stored(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp sent = rs.getTimestamp("sent_at");
        return new StoredReport(
                rs.getDate("week_start").toLocalDate(),
                rs.getTimestamp("generated_at").toInstant(),
                sent == null ? null : sent.toInstant(),
                rs.getString("recipients"),
                rs.getString("summary"),
                rs.getString("summary_model"),
                json.readValue(rs.getString("data"), WeeklyReport.class),
                false);
    }
}
