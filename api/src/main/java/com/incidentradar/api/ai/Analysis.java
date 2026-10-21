package com.incidentradar.api.ai;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/**
 * The structured answer the model must return. The JSON schema sent to the API is derived from
 * these records, and the descriptions below are part of what the model reads.
 */
public record Analysis(
        @JsonPropertyDescription("Two or three sentences: what is observed, without speculating on the cause.")
        String summary,

        @JsonPropertyDescription("Observations directly supported by the evidence. Each one cites evidence ids.")
        List<Fact> facts,

        @JsonPropertyDescription("Possible causes, most likely first. Hypotheses, not conclusions.")
        List<Hypothesis> hypotheses,

        @JsonPropertyDescription(
                "Information that is not in the evidence and would help confirm or rule out a hypothesis.")
        List<String> missingInformation,

        @JsonPropertyDescription("False when the evidence is too thin to rank causes with any confidence.")
        boolean evidenceSufficient) {

    public record Fact(
            String statement,

            @JsonPropertyDescription(
                    "Ids of the evidence items (e.g. L12, D3, M2026-10-10T13:20:00Z, E5) supporting it.")
            List<String> evidence) {}

    public enum Confidence {
        LOW,
        MEDIUM,
        HIGH
    }

    public record Hypothesis(
            @JsonPropertyDescription("1 for the most likely.")
            int rank,

            String statement,
            Confidence confidence,

            @JsonPropertyDescription("Ids of the evidence items supporting this hypothesis.")
            List<String> evidence,

            @JsonPropertyDescription(
                    "Concrete checks a developer can run to confirm or rule it out. Never run them yourself.")
            List<String> checks) {}
}
