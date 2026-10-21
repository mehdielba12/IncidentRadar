package com.incidentradar.api.ingest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire format of the ingestion endpoint. */
public final class IngestDtos {

    private IngestDtos() {}

    public record IngestBatch(List<IngestEvent> events) {}

    /**
     * One event. {@code type} selects which fields are used:
     *
     * <ul>
     *   <li>{@code log}: level, message, requestId (optional)
     *   <li>{@code request}: route (normalised, e.g. {@code /api/orders/{id}}), status, durationMs, requestId
     *       (optional; the same id measured by two services reveals that one calls the other)
     *   <li>{@code heartbeat}: no extra field
     *   <li>{@code deployment}: version, description (optional)
     * </ul>
     */
    public record IngestEvent(
            String type,
            UUID eventId,
            Instant timestamp,
            String level,
            String message,
            String requestId,
            String route,
            Integer status,
            Integer durationMs,
            String version,
            String description) {}

    public record Rejection(int index, String reason) {}

    /**
     * @param accepted   events stored
     * @param duplicates events ignored because their eventId was already received
     * @param rejected   invalid events, by position in the batch; the others are still stored
     */
    public record IngestResult(int accepted, int duplicates, List<Rejection> rejected) {}
}
