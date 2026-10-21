package com.incidentradar.api.incident;

import com.incidentradar.api.incident.IncidentDtos.IncidentDetail;
import com.incidentradar.api.logs.LogDtos.LogEntry;
import com.incidentradar.api.metrics.MetricsDtos.DeploymentResponse;
import com.incidentradar.api.metrics.MetricsDtos.TimeSeries;
import com.incidentradar.api.metrics.MetricsQueryService;
import com.incidentradar.api.metrics.TimeRange;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gathers the evidence around an incident: deployments, metrics and error logs of its service,
 * from 30 minutes before the first detection to the resolution (or now), plus its history.
 */
@Service
@Transactional(readOnly = true)
public class TimelineService {

    static final Duration BEFORE = Duration.ofMinutes(30);
    static final Duration AFTER_RESOLUTION = Duration.ofMinutes(5);
    static final Duration MAX_SPAN = Duration.ofDays(2);
    private static final int MAX_LOGS = 200;

    /**
     * @param minutesBeforeDetection set for deployments shortly before the first detection: a time
     *                               hint for the investigation, not a proven cause
     */
    public record TimelineDeployment(DeploymentResponse deployment, Long minutesBeforeDetection) {}

    public record Timeline(
            IncidentDetail detail,
            Instant from,
            Instant to,
            TimeSeries metrics,
            List<TimelineDeployment> deployments,
            List<LogEntry> logs,
            boolean logsTruncated) {}

    private final IncidentQueryService incidents;
    private final MetricsQueryService metrics;
    private final NamedParameterJdbcTemplate jdbc;

    public TimelineService(
            IncidentQueryService incidents, MetricsQueryService metrics, NamedParameterJdbcTemplate jdbc) {
        this.incidents = incidents;
        this.metrics = metrics;
        this.jdbc = jdbc;
    }

    public Optional<Timeline> build(long organizationId, long incidentId, Instant now) {
        return incidents.find(organizationId, incidentId).map(detail -> {
            var incident = detail.incident();
            Instant from = incident.firstDetectedAt().minus(BEFORE);
            Instant end = incident.resolvedAt() != null ? incident.resolvedAt().plus(AFTER_RESOLUTION) : now;
            if (end.isAfter(now)) {
                end = now;
            }
            if (end.isAfter(from.plus(MAX_SPAN))) {
                end = from.plus(MAX_SPAN); // keeps a long-forgotten incident's timeline readable
            }
            var range = TimeRange.of(from, end);

            var deployments = metrics.deployments(organizationId, incident.serviceId(), range).stream()
                    .map(d -> new TimelineDeployment(d, minutesBefore(d.timestamp(), incident.firstDetectedAt())))
                    .toList();
            var logs = errorLogs(incident.serviceId(), range);
            boolean truncated = logs.size() > MAX_LOGS;

            return new Timeline(
                    detail,
                    range.from(),
                    range.to(),
                    metrics.timeSeries(incident.serviceId(), range),
                    deployments,
                    truncated ? logs.subList(0, MAX_LOGS) : logs,
                    truncated);
        });
    }

    private static Long minutesBefore(Instant deployedAt, Instant firstDetection) {
        if (deployedAt.isAfter(firstDetection)) {
            return null;
        }
        long minutes = Duration.between(deployedAt, firstDetection).toMinutes();
        return minutes <= BEFORE.toMinutes() ? minutes : null;
    }

    private List<LogEntry> errorLogs(long serviceId, TimeRange range) {
        return jdbc.query(
                """
                SELECT l.id, l.service_id, s.name, l.event_id, l.ts, l.level, l.message, l.request_id, l.received_at
                FROM log_events l JOIN services s ON s.id = l.service_id
                WHERE l.service_id = :serviceId AND l.ts >= :from AND l.ts < :to AND l.level IN ('ERROR', 'WARN')
                ORDER BY l.ts DESC, l.id DESC
                LIMIT :limit
                """,
                new MapSqlParameterSource()
                        .addValue("serviceId", serviceId)
                        .addValue("from", Timestamp.from(range.from()))
                        .addValue("to", Timestamp.from(range.to()))
                        .addValue("limit", MAX_LOGS + 1),
                (rs, n) -> new LogEntry(
                        rs.getLong("id"),
                        rs.getLong("service_id"),
                        rs.getString("name"),
                        rs.getObject("event_id", UUID.class),
                        rs.getTimestamp("ts").toInstant(),
                        rs.getString("level"),
                        rs.getString("message"),
                        rs.getString("request_id"),
                        rs.getTimestamp("received_at").toInstant()));
    }
}
