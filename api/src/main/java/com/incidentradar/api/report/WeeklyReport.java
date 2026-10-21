package com.incidentradar.api.report;

import java.time.LocalDate;
import java.util.List;

/**
 * What happened in one week (Monday 00:00 UTC to the next Monday): the figures of the weekly report, stored as JSON
 * with the summary written from them.
 *
 * @param previous the same figures for the week before, to compare
 */
public record WeeklyReport(
        LocalDate weekStart,
        LocalDate weekEnd,
        String organizationName,
        Incidents incidents,
        Incidents previous,
        List<Day> perDay,
        List<Named> topServices,
        List<Named> byRule,
        List<LongIncident> longest,
        List<Slo> slos,
        List<Uptime> uptime,
        Errors errors,
        Traffic traffic,
        long deployments) {

    /**
     * @param mttaSeconds median time to take charge
     * @param mttrSeconds median time to resolve
     */
    public record Incidents(
            long opened, long critical, long resolved, long stillOpen, Double mttaSeconds, Double mttrSeconds) {}

    public record Day(LocalDate day, long critical, long warning) {}

    public record Named(String name, long count) {}

    public record LongIncident(long id, String title, String service, long durationSeconds, boolean resolved) {}

    /** Current state of a service objective when the report was made. */
    public record Slo(String service, double objective, Double availability, Double budgetRemaining) {}

    public record Uptime(String name, String service, Double availability, long failures) {}

    /**
     * @param newGroups   errors seen for the first time this week
     * @param occurrences ERROR logs grouped this week (logs are kept 7 days: the first hours may be missing)
     */
    public record Errors(long newGroups, long regressions, long occurrences, List<ErrorItem> top) {}

    public record ErrorItem(long id, String title, String service, long occurrences, boolean isNew) {}

    public record Traffic(long requests, Double errorRate) {}
}
