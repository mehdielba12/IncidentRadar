package com.incidentradar.api.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.beta.messages.BetaContentBlockParam;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.BetaToolResultBlockParam;
import com.anthropic.models.beta.messages.BetaToolUseBlock;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.incidentradar.api.ai.AnalysisModel.AnalysisUnavailableException;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/**
 * The assistant on Claude: a manual tool loop on the Messages API (beta endpoint, for server-side fallbacks on
 * refusal). Each response is appended unchanged before the tool results, so thinking blocks are passed back as
 * the API expects. Created only when an API key is configured.
 */
@Component
@ConditionalOnExpression("!'${incidentradar.ai.api-key:}'.isBlank()")
class ClaudeAssistantModel implements AssistantModel {

    private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";
    /** Tool rounds before the assistant must answer with what it has. */
    static final int MAX_ROUNDS = 8;

    private final AnthropicClient client;
    private final AiProperties properties;

    ClaudeAssistantModel(AiProperties properties) {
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
    public Reply reply(String system, List<Turn> conversation, List<ToolSpec> tools, ToolExecutor executor) {
        var builder = MessageCreateParams.builder()
                .model(properties.model())
                .maxTokens(16_000L)
                .system(system)
                .addBeta(FALLBACK_BETA)
                .fallbacksDefault()
                .outputConfig(BetaOutputConfig.builder().effort(effort()).build());
        for (var tool : tools) {
            builder.addTool(BetaTool.builder()
                    .name(tool.name())
                    .description(tool.description())
                    .inputSchema(BetaTool.InputSchema.builder()
                            .properties(JsonValue.from(tool.properties()))
                            .required(tool.required())
                            .build())
                    .build());
        }
        for (var turn : conversation) {
            if ("assistant".equals(turn.role())) {
                builder.addAssistantMessage(turn.text());
            } else {
                builder.addUserMessage(turn.text());
            }
        }

        var calls = new ArrayList<ToolCall>();
        try {
            for (int round = 0; ; round++) {
                BetaMessage response = client.beta().messages().create(builder.build());
                var stop = response.stopReason().orElse(null);
                if (BetaStopReason.REFUSAL.equals(stop)) {
                    throw new AnalysisUnavailableException("The model declined to answer this question", null);
                }
                List<BetaToolUseBlock> uses = response.content().stream()
                        .flatMap(block -> block.toolUse().stream())
                        .toList();
                if (!BetaStopReason.TOOL_USE.equals(stop) || uses.isEmpty()) {
                    String text = response.content().stream()
                            .flatMap(block -> block.text().stream())
                            .map(t -> t.text())
                            .reduce("", (a, b) -> a.isEmpty() ? b : a + "\n\n" + b)
                            .strip();
                    if (text.isEmpty()) {
                        throw new AnalysisUnavailableException("The model returned no answer", null);
                    }
                    return new Reply(text, calls);
                }
                // The response goes back unchanged, then one user message with every tool result.
                builder.addMessage(response);
                var results = new ArrayList<BetaContentBlockParam>();
                for (var use : uses) {
                    Map<String, Object> input = input(use);
                    calls.add(new ToolCall(use.name(), input));
                    String result = round + 1 >= MAX_ROUNDS
                            ? "{\"error\": \"Tool budget reached: answer now with what you have.\"}"
                            : executor.execute(use.name(), input);
                    results.add(BetaContentBlockParam.ofToolResult(BetaToolResultBlockParam.builder()
                            .toolUseId(use.id())
                            .content(result)
                            .build()));
                }
                builder.addMessage(BetaMessageParam.builder()
                        .role(BetaMessageParam.Role.USER)
                        .contentOfBetaContentBlockParams(results)
                        .build());
            }
        } catch (UnauthorizedException e) {
            throw new AnalysisUnavailableException("The AI provider rejected the API key", e);
        } catch (RateLimitException e) {
            throw new AnalysisUnavailableException("The AI provider is rate limiting requests; try again later", e);
        } catch (AnthropicException e) {
            throw new AnalysisUnavailableException("The AI provider is unavailable", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> input(BetaToolUseBlock use) {
        try {
            Map<String, Object> map = use._input().convert(Map.class);
            return map == null ? Map.of() : map;
        } catch (RuntimeException e) {
            return new LinkedHashMap<>();
        }
    }

    private BetaOutputConfig.Effort effort() {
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
