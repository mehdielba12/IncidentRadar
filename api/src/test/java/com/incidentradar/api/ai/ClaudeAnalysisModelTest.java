package com.incidentradar.api.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Builds the real request without sending it: checks the derived JSON schema passes the SDK's local validation. */
class ClaudeAnalysisModelTest {

    @Test
    void buildsAStructuredRequestWithFallbacks() {
        var properties = new AiProperties(
                "unused", "claude-opus-5-5", "medium", Duration.ofSeconds(60), Duration.ofSeconds(60), 40, 500);

        var params = ClaudeAnalysisModel.request(properties, "system prompt", "evidence");

        var raw = params.rawParams();
        assertThat(raw.model().asString()).isEqualTo("claude-opus-5-5");
        assertThat(raw.betas().orElseThrow().toString()).contains("server-side-fallback-2026-07-01");
        assertThat(raw.fallbacks()).isPresent();
        assertThat(raw.outputConfig().orElseThrow().format()).isPresent();
    }
}
