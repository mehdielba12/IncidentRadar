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
    NEW_ERROR,
    /** A business metric over the window (sum, or average for gauges) below {@code threshold}. */
    METRIC_BELOW,
    /** A business metric over the window above {@code threshold}. */
    METRIC_ABOVE,
    /**
     * A business metric dropped by more than {@code threshold} (0..1) against the same window the day before, whose
     * value is at least {@code min_requests}.
     */
    METRIC_DROP
}
