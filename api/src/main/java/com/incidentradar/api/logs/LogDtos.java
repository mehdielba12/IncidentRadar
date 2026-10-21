package com.incidentradar.api.logs;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class LogDtos {

    private LogDtos() {}

    public record LogEntry(
            long id,
            long serviceId,
            String serviceName,
            UUID eventId,
            Instant timestamp,
            String level,
            String message,
            String requestId,
            Instant receivedAt,
            String exceptionType,
            Long errorGroupId) {

        /** Without error details (timeline, traces). */
        public LogEntry(
                long id,
                long serviceId,
                String serviceName,
                UUID eventId,
                Instant timestamp,
                String level,
                String message,
                String requestId,
                Instant receivedAt) {
            this(id, serviceId, serviceName, eventId, timestamp, level, message, requestId, receivedAt, null, null);
        }
    }

    public record LogPage(List<LogEntry> items, int page, int size, long total) {}
}
