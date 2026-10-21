package com.incidentradar.common.incident;

/** What a custom rule watches (see migration V17). */
public enum CustomKind {
    /** At least {@code threshold} logs containing the pattern over the window. */
    LOG_PATTERN,
    /** p95 of one route above {@code threshold} ms, with enough requests. */
    ROUTE_LATENCY,
    /** Share of 5xx of one route above {@code threshold} (0..1), with enough requests. */
    ROUTE_ERROR_RATE,
    /** An error group first seen, or seen again after its fix, over the window. */
    NEW_ERROR
}
