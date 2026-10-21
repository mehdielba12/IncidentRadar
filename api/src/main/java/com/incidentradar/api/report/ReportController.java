package com.incidentradar.api.report;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.report.WeeklyReportService.StoredReport;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Weekly reports: the stored ones, a preview of a week not stored yet, sending one now, and the on/off setting. */
@RestController
@RequestMapping("/api/reports")
public class ReportController {

    public record Settings(boolean enabled) {}

    public record Sent(StoredReport report, List<String> recipients) {}

    /**
     * @param lastWeek the last complete week, whose report the page proposes when it is not stored yet
     */
    public record ReportList(boolean enabled, LocalDate lastWeek, List<StoredReport> reports) {}

    private final WeeklyReportService reports;

    public ReportController(WeeklyReportService reports) {
        this.reports = reports;
    }

    @GetMapping
    public ReportList list(@AuthenticationPrincipal AuthenticatedUser user) {
        return new ReportList(
                reports.enabled(user.organizationId()),
                WeeklyReportBuilder.lastWeek(Instant.now()),
                reports.list(user.organizationId()));
    }

    /** A stored report, or a preview (figures only, nothing stored) of a recent week. */
    @GetMapping("/{week}")
    public StoredReport get(
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @AuthenticationPrincipal AuthenticatedUser user) {
        check(week);
        return reports.find(user.organizationId(), week)
                .orElseGet(() -> reports.preview(user.organizationId(), week, Instant.now()));
    }

    /** Generates (once) and emails the report of that week now. */
    @PostMapping("/{week}/send")
    @PreAuthorize("hasRole('ADMIN')")
    public Sent send(
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @AuthenticationPrincipal AuthenticatedUser admin) {
        check(week);
        var stored = reports.generate(admin.organizationId(), week, Instant.now());
        var recipients = reports.send(admin.organizationId(), stored, true);
        return new Sent(reports.find(admin.organizationId(), week).orElse(stored), recipients);
    }

    @PutMapping("/settings")
    @PreAuthorize("hasRole('ADMIN')")
    public Settings settings(@RequestBody Settings settings, @AuthenticationPrincipal AuthenticatedUser admin) {
        reports.setEnabled(admin.organizationId(), settings.enabled());
        return settings;
    }

    private static void check(LocalDate week) {
        if (week.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A report week starts on a Monday");
        }
        LocalDate current = WeeklyReportBuilder.weekStart(LocalDate.now(java.time.ZoneOffset.UTC));
        if (!week.isBefore(current)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The week is not over yet");
        }
        if (week.isBefore(current.minusWeeks(26))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reports go back 26 weeks");
        }
    }
}
