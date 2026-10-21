package com.incidentradar.api.ai;

/** A language model able to produce an {@link Analysis}. Replaced by a fake in tests. */
public interface AnalysisModel {

    /** Model identifier recorded with each analysis. */
    String name();

    /**
     * @throws AnalysisUnavailableException when the provider fails, times out or declines
     */
    Analysis analyze(String systemPrompt, String evidence);

    class AnalysisUnavailableException extends RuntimeException {
        public AnalysisUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
