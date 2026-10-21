package com.incidentradar.api.incident;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.util.List;

public final class IncidentDtos {

    private IncidentDtos() {}

    /**
     * @param conditionActive whether the rule condition was still satisfied at the last evaluation
     * @param triggerValues   measured values at the last detection (raw JSON object)
     */
    public record IncidentSummary(
            long id,
            String title,
            String status,
            String severity,
            long serviceId,
            String serviceName,
            String ruleType,
            String ruleName,
            long ruleId,
            Instant firstDetectedAt,
            Instant lastDetectedAt,
            int detectionCount,
            boolean conditionActive,
            @JsonRawValue String triggerValues,
            Long assigneeId,
            String assigneeName,
            Instant resolvedAt) {}

    public record IncidentEvent(
            long id,
            String type,
            Long authorId,
            String authorName,
            @JsonRawValue String payload,
            Instant createdAt) {}

    public record IncidentDetail(IncidentSummary incident, List<IncidentEvent> events) {}

    public record OpenCount(long open, long critical) {}
}
