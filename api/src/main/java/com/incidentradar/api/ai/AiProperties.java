package com.incidentradar.api.ai;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the incident analysis assistant ({@code incidentradar.ai.*}).
 *
 * @param apiKey      Anthropic API key; the assistant is disabled when empty
 * @param model       Claude model id
 * @param effort      reasoning effort: low, medium, high, xhigh or max
 * @param timeout     maximum time for one analysis
 * @param cooldown    minimum time between two analyses of the same incident (cost control)
 * @param maxLogs     error logs sent to the model, most recent first
 * @param maxLogChars characters kept per log message
 */
@ConfigurationProperties("incidentradar.ai")
public record AiProperties(
        String apiKey,
        @DefaultValue("claude-opus-5-5") String model,
        @DefaultValue("medium") String effort,
        @DefaultValue("120s") Duration timeout,
        @DefaultValue("60s") Duration cooldown,
        @DefaultValue("40") int maxLogs,
        @DefaultValue("500") int maxLogChars) {

    public boolean enabled() {
        return apiKey != null && !apiKey.isBlank();
    }
}
