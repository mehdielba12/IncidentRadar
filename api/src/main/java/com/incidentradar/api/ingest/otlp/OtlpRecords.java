package com.incidentradar.api.ingest.otlp;

import java.util.Map;

/** What IncidentRadar reads from OTLP, whatever the encoding (protobuf or JSON). */
final class OtlpRecords {

    private OtlpRecords() {}

    static final int SPAN_KIND_SERVER = 2;
    static final int STATUS_CODE_ERROR = 2;

    /**
     * One span.
     *
     * @param resource   attributes of the process that produced it ({@code service.version}…)
     * @param traceId    lowercase hex, empty when absent
     * @param attributes values are String, Long, Double or Boolean (arrays and maps as their text)
     */
    record Span(
            Map<String, Object> resource,
            String traceId,
            String spanId,
            String name,
            int kind,
            long startNanos,
            long endNanos,
            Map<String, Object> attributes,
            int statusCode) {}

    /** One log record; {@code body} as text. */
    record Log(
            Map<String, Object> resource,
            long timeNanos,
            long observedNanos,
            int severityNumber,
            String severityText,
            String body,
            String traceId,
            String spanId,
            Map<String, Object> attributes) {}
}
