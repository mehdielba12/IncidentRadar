package com.incidentradar.common.incident;

public enum RuleType {
    /** Share of 5xx responses over the window above the threshold (0..1), with enough requests. */
    HIGH_ERROR_RATE,
    /** p95 response time over the window above the threshold (ms), with enough requests. */
    HIGH_LATENCY,
    /** No heartbeat for more than the threshold (seconds). Signals a lost signal, not a proven crash. */
    SILENT_SERVICE,
    /**
     * Statistical: the current window departs from the service's previous hour by more than the threshold
     * (in standard deviations): latency far above its usual level, or traffic far below it.
     */
    ANOMALY,
    /**
     * For services with an SLO: the error budget burns faster than the threshold (burn rate) over the window
     * and over its last twelfth, so a short spike alone does not alert and a stopped burn clears quickly.
     */
    SLO_BURN,
    /**
     * An uptime check of the service failed this many times in a row (threshold = consecutive failures): the
     * site does not answer, or answers wrong, to a request made from outside like a visitor's.
     */
    UPTIME,
    /** A rule written by the organization ({@link CustomKind}): log pattern, route latency or errors, new error. */
    CUSTOM
}
