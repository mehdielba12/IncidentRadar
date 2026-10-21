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
            Instant receivedAt) {}

    public record LogPage(List<LogEntry> items, int page, int size, long total) {}
}
