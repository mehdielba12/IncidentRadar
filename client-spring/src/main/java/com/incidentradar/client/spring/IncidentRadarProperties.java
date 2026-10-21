package com.incidentradar.client.spring;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code incidentradar.*} settings of a monitored application.
 *
 * @param url               IncidentRadar base URL; the integration is off when empty
 * @param ingestionKey      key of this service (from an environment variable, never committed)
 * @param version           version reported as a deployment event at startup
 * @param heartbeatInterval interval between heartbeats
 */
@ConfigurationProperties("incidentradar")
public record IncidentRadarProperties(
        String url,
        String ingestionKey,
        @DefaultValue("unknown") String version,
        @DefaultValue("15s") Duration heartbeatInterval) {}
