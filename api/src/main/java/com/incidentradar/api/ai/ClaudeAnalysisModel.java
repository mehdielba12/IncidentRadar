package com.incidentradar.api.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonSchemaLocalValidation;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import jakarta.annotation.PreDestroy;
import java.util.Locale;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/**
 * Claude, through the official Anthropic Java SDK. Created only when an API key is configured.
 *
 * <p>Structured outputs constrain the answer to the {@link Analysis} schema. Server-side fallbacks
 * are enabled: if the model declines the request, the API retries it on another model instead of
 * returning a refusal.
 */
@Component
@ConditionalOnExpression("!'${incidentradar.ai.api-key:}'.isBlank()")
class ClaudeAnalysisModel implements AnalysisModel {

    private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";

    private final AnthropicClient client;
    private final AiProperties properties;

    ClaudeAnalysisModel(AiProperties properties) {
        this.properties = properties;
        this.client = AnthropicOkHttpClient.builder()
                .apiKey(properties.apiKey())
                .timeout(properties.timeout())
                .maxRetries(2)
                .build();
    }

    @Override
    public String name() {
        return properties.model();
    }

    @Override
    public Analysis analyze(String systemPrompt, String evidence) {
        var params = request(properties, systemPrompt, evidence);
        try {
            var response = client.beta().messages().create(params);
            var stop = response.stopReason().orElse(null);
            if (BetaStopReason.REFUSAL.equals(stop)) {
                throw new AnalysisUnavailableException("The model declined to analyse this incident", null);
            }
            if (BetaStopReason.MAX_TOKENS.equals(stop)) {
                throw new AnalysisUnavailableException("The analysis was cut off before it was complete", null);
            }
            return response.content().stream()
                    .flatMap(block -> block.text().stream())
                    .map(text -> text.text())
                    .findFirst()
                    .orElseThrow(() -> new AnalysisUnavailableException("The model returned no analysis", null));
        } catch (UnauthorizedException e) {
            throw new AnalysisUnavailableException("The AI provider rejected the API key", e);
        } catch (RateLimitException e) {
            throw new AnalysisUnavailableException("The AI provider is rate limiting requests; try again later", e);
        } catch (AnthropicException e) {
            // Includes 5xx, timeouts and network errors, already retried twice by the SDK.
            throw new AnalysisUnavailableException("The AI provider is unavailable", e);
        }
    }

    /**
     * The request: structured output validated locally against the {@link Analysis} schema, and
     * server-side fallbacks so a refusal is retried on another model.
     */
    static StructuredMessageCreateParams<Analysis> request(AiProperties properties, String system, String evidence) {
        return MessageCreateParams.builder()
                .model(properties.model())
                .maxTokens(16_000L)
                .system(system)
                .addUserMessage(evidence)
                .addBeta(FALLBACK_BETA)
                .fallbacksDefault()
                .outputConfig(Analysis.class, effort(properties), JsonSchemaLocalValidation.YES)
                .build();
    }

    private static BetaOutputConfig.Effort effort(AiProperties properties) {
        return switch (properties.effort().toLowerCase(Locale.ROOT)) {
            case "low" -> BetaOutputConfig.Effort.LOW;
            case "high" -> BetaOutputConfig.Effort.HIGH;
            case "xhigh" -> BetaOutputConfig.Effort.XHIGH;
            case "max" -> BetaOutputConfig.Effort.MAX;
            default -> BetaOutputConfig.Effort.MEDIUM;
        };
    }

    @PreDestroy
    void close() {
        client.close();
    }
}
