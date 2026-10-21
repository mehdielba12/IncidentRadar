package com.incidentradar.api.ai;

import java.util.List;
import java.util.Map;

/**
 * A language model that answers questions about the platform by calling read-only tools. Replaced by a fake in
 * tests. The conversation is kept by the browser and sent whole with each question (text only).
 */
public interface AssistantModel {

    String name();

    /**
     * @param conversation previous turns then the new question (last, role "user")
     * @throws AnalysisModel.AnalysisUnavailableException when the provider fails, times out or declines
     */
    Reply reply(String system, List<Turn> conversation, List<ToolSpec> tools, ToolExecutor executor);

    /** @param role "user" or "assistant" */
    record Turn(String role, String text) {}

    /** A tool the model may call: JSON Schema properties of its input. */
    record ToolSpec(String name, String description, Map<String, Object> properties, List<String> required) {}

    /** Runs one tool call; returns its result as text (JSON). Never throws for a bad input: it says so. */
    interface ToolExecutor {
        String execute(String name, Map<String, Object> input);
    }

    record ToolCall(String name, Map<String, Object> input) {}

    record Reply(String text, List<ToolCall> toolCalls) {}
}
