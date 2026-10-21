package com.incidentradar.common.metrics;

import java.time.Duration;

/** Calls between services, found from the request ids two services both measured. */
public final class ServiceCalls {

    /** A call lasts far less than this: callers ending this long after a window are still looked for. */
    public static final Duration CALLER_SLACK = Duration.ofMinutes(1);

    private ServiceCalls() {}

    /**
     * Every request made by one service to another, with the caller's id: among the requests of other
     * services carrying the same request id and enclosing it (started before, lasted longer), the caller is
     * the closest one, the shortest. With gateway → commandes → catalogue all sharing an id, the catalogue
     * is called by commandes, not by the gateway. Parameters: requests from, to (callers may end after the
     * window), then callees from, to.
     */
    public static final String SQL = """
            WITH r AS (
                SELECT m.service_id, s.organization_id, m.request_id, m.http_status, m.duration_ms, m.ts,
                       m.ts - make_interval(secs => m.duration_ms / 1000.0) AS started
                FROM request_metrics m JOIN services s ON s.id = m.service_id
                WHERE m.request_id IS NOT NULL AND m.ts >= ? AND m.ts < ?
            )
            SELECT DISTINCT ON (b.service_id, b.request_id, b.ts)
                   a.service_id AS caller, b.service_id AS callee, b.http_status, b.ts
            FROM r b
            JOIN r a ON a.request_id = b.request_id AND a.service_id <> b.service_id
                    AND a.organization_id = b.organization_id
                    AND a.started <= b.started AND a.duration_ms >= b.duration_ms
            WHERE b.ts >= ? AND b.ts < ?
            ORDER BY b.service_id, b.request_id, b.ts, a.duration_ms, a.started DESC
            """;
}
