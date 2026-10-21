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
     *   <li>{@code log}: level, message, requestId (optional), exceptionType and stackTrace (optional: an
     *       exception's class and its stack trace, used to group errors)
     *   <li>{@code request}: route (normalised, e.g. {@code /api/orders/{id}}), status, durationMs, requestId
     *       (optional; the same id measured by two services reveals that one calls the other)
     *   <li>{@code heartbeat}: no extra field
     *   <li>{@code deployment}: version, description (optional)
     *   <li>{@code metric}: name (lowercase letters, digits, {@code _} and {@code .}), value: a business number,
     *       e.g. {@code orders} = 1 per order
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
            String description,
            String exceptionType,
            String stackTrace,
            String name,
            Double value) {

        /** Without metric fields. */
        public IngestEvent(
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
                String description,
                String exceptionType,
                String stackTrace) {
            this(
                    type,
                    eventId,
                    timestamp,
                    level,
                    message,
                    requestId,
                    route,
                    status,
                    durationMs,
                    version,
                    description,
                    exceptionType,
                    stackTrace,
                    null,
                    null);
        }

        /** Without exception details. */
        public IngestEvent(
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
                String description) {
            this(
                    type,
                    eventId,
                    timestamp,
                    level,
                    message,
                    requestId,
                    route,
                    status,
                    durationMs,
                    version,
                    description,
                    null,
                    null);
        }
    }

    public record Rejection(int index, String reason) {}

    /**
     * @param accepted   events stored
     * @param duplicates events ignored because their eventId was already received
     * @param rejected   invalid events, by position in the batch; the others are still stored
     */
    public record IngestResult(int accepted, int duplicates, List<Rejection> rejected) {}
}
