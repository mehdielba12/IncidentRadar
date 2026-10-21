package com.incidentradar.api.demo;

/** The failures a visitor can start on the demo catalogue, and the rule each one is meant to trigger. */
public enum DemoScenario {
    /** 40 % of requests fail: "Erreurs élevées" on the catalogue, then on commandes, its caller. */
    ERRORS(0.4, 0),
    /** 1.5 s added to every request: "Latence élevée" (fixed 1 000 ms threshold). */
    LATENCY(0, 1500),
    /** 250 ms added: below every fixed threshold, only the statistical rule notices it. */
    SUBTLE(0, 250);

    final double errorRate;
    final long extraLatencyMs;

    DemoScenario(double errorRate, long extraLatencyMs) {
        this.errorRate = errorRate;
        this.extraLatencyMs = extraLatencyMs;
    }
}
