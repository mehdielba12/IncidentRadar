package com.incidentradar.api.ingest.otlp;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Reads OTLP/HTTP export requests, in both encodings of the specification: binary protobuf (the default of
 * most SDKs) and JSON. JSON differs from protobuf's canonical JSON: ids are hex strings, 64-bit integers may be
 * strings, and enums may be numbers or names.
 */
final class OtlpDecoder {

    private OtlpDecoder() {}

    static class MalformedException extends RuntimeException {
        MalformedException(String message) {
            super(message);
        }
    }

    // --- protobuf -------------------------------------------------------------------------------------

    static List<OtlpRecords.Span> spans(byte[] protobuf) {
        ExportTraceServiceRequest request;
        try {
            request = ExportTraceServiceRequest.parseFrom(protobuf);
        } catch (InvalidProtocolBufferException e) {
            throw new MalformedException("not an OTLP trace export (protobuf)");
        }
        var spans = new ArrayList<OtlpRecords.Span>();
        for (var resourceSpans : request.getResourceSpansList()) {
            var resource = attributes(resourceSpans.getResource().getAttributesList());
            for (var scope : resourceSpans.getScopeSpansList()) {
                for (var s : scope.getSpansList()) {
                    spans.add(new OtlpRecords.Span(
                            resource,
                            hex(s.getTraceId()),
                            hex(s.getSpanId()),
                            s.getName(),
                            s.getKindValue(),
                            s.getStartTimeUnixNano(),
                            s.getEndTimeUnixNano(),
                            attributes(s.getAttributesList()),
                            s.getStatus().getCodeValue()));
                }
            }
        }
        return spans;
    }

    static List<OtlpRecords.Log> logs(byte[] protobuf) {
        ExportLogsServiceRequest request;
        try {
            request = ExportLogsServiceRequest.parseFrom(protobuf);
        } catch (InvalidProtocolBufferException e) {
            throw new MalformedException("not an OTLP logs export (protobuf)");
        }
        var logs = new ArrayList<OtlpRecords.Log>();
        for (var resourceLogs : request.getResourceLogsList()) {
            var resource = attributes(resourceLogs.getResource().getAttributesList());
            for (var scope : resourceLogs.getScopeLogsList()) {
                for (var r : scope.getLogRecordsList()) {
                    logs.add(new OtlpRecords.Log(
                            resource,
                            r.getTimeUnixNano(),
                            r.getObservedTimeUnixNano(),
                            r.getSeverityNumberValue(),
                            r.getSeverityText(),
                            text(r.getBody()),
                            hex(r.getTraceId()),
                            hex(r.getSpanId()),
                            attributes(r.getAttributesList())));
                }
            }
        }
        return logs;
    }

    private static Map<String, Object> attributes(List<KeyValue> attributes) {
        var map = new LinkedHashMap<String, Object>();
        for (var kv : attributes) {
            map.put(kv.getKey(), value(kv.getValue()));
        }
        return map;
    }

    private static Object value(AnyValue v) {
        return switch (v.getValueCase()) {
            case STRING_VALUE -> v.getStringValue();
            case INT_VALUE -> v.getIntValue();
            case DOUBLE_VALUE -> v.getDoubleValue();
            case BOOL_VALUE -> v.getBoolValue();
            default -> text(v);
        };
    }

    private static String text(AnyValue v) {
        return switch (v.getValueCase()) {
            case STRING_VALUE -> v.getStringValue();
            case INT_VALUE -> String.valueOf(v.getIntValue());
            case DOUBLE_VALUE -> String.valueOf(v.getDoubleValue());
            case BOOL_VALUE -> String.valueOf(v.getBoolValue());
            case ARRAY_VALUE ->
                v.getArrayValue().getValuesList().stream()
                        .map(OtlpDecoder::text)
                        .toList()
                        .toString();
            case KVLIST_VALUE -> {
                var map = new LinkedHashMap<String, String>();
                v.getKvlistValue().getValuesList().forEach(kv -> map.put(kv.getKey(), text(kv.getValue())));
                yield map.toString();
            }
            case BYTES_VALUE -> HexFormat.of().formatHex(v.getBytesValue().toByteArray());
            default -> ""; // not set, or a newer value kind
        };
    }

    private static String hex(ByteString id) {
        return id.isEmpty() ? "" : HexFormat.of().formatHex(id.toByteArray());
    }

    // --- JSON -----------------------------------------------------------------------------------------

    static List<OtlpRecords.Span> spans(JsonNode request) {
        var spans = new ArrayList<OtlpRecords.Span>();
        for (var resourceSpans : array(request, "resourceSpans")) {
            var resource = attributes(resourceSpans.path("resource").path("attributes"));
            for (var scope : array(resourceSpans, "scopeSpans")) {
                for (var s : array(scope, "spans")) {
                    spans.add(new OtlpRecords.Span(
                            resource,
                            id(s.path("traceId")),
                            id(s.path("spanId")),
                            s.path("name").asString(""),
                            enumValue(s.path("kind"), "SPAN_KIND_", List.of("UNSPECIFIED", "INTERNAL", "SERVER")),
                            uint64(s.path("startTimeUnixNano")),
                            uint64(s.path("endTimeUnixNano")),
                            attributes(s.path("attributes")),
                            enumValue(s.path("status").path("code"), "STATUS_CODE_", List.of("UNSET", "OK", "ERROR"))));
                }
            }
        }
        return spans;
    }

    static List<OtlpRecords.Log> logs(JsonNode request) {
        var logs = new ArrayList<OtlpRecords.Log>();
        for (var resourceLogs : array(request, "resourceLogs")) {
            var resource = attributes(resourceLogs.path("resource").path("attributes"));
            for (var scope : array(resourceLogs, "scopeLogs")) {
                for (var r : array(scope, "logRecords")) {
                    logs.add(new OtlpRecords.Log(
                            resource,
                            uint64(r.path("timeUnixNano")),
                            uint64(r.path("observedTimeUnixNano")),
                            severity(r.path("severityNumber")),
                            r.path("severityText").asString(""),
                            text(r.path("body")),
                            id(r.path("traceId")),
                            id(r.path("spanId")),
                            attributes(r.path("attributes"))));
                }
            }
        }
        return logs;
    }

    private static Iterable<JsonNode> array(JsonNode node, String field) {
        var value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new MalformedException(field + " must be an array");
        }
        return value;
    }

    private static Map<String, Object> attributes(JsonNode attributes) {
        var map = new LinkedHashMap<String, Object>();
        if (attributes.isArray()) {
            for (var kv : attributes) {
                map.put(kv.path("key").asString(""), value(kv.path("value")));
            }
        }
        return map;
    }

    private static Object value(JsonNode v) {
        if (v.has("stringValue")) {
            return v.get("stringValue").asString("");
        }
        if (v.has("intValue")) {
            return uint64(v.get("intValue"));
        }
        if (v.has("doubleValue")) {
            return v.get("doubleValue").asDouble();
        }
        if (v.has("boolValue")) {
            return v.get("boolValue").asBoolean();
        }
        return text(v);
    }

    private static String text(JsonNode v) {
        if (v.isMissingNode() || v.isNull()) {
            return "";
        }
        if (v.has("stringValue")) {
            return v.get("stringValue").asString("");
        }
        if (v.has("intValue") || v.has("doubleValue") || v.has("boolValue")) {
            return String.valueOf(value(v));
        }
        if (v.has("arrayValue")) {
            var values = new ArrayList<String>();
            v.path("arrayValue").path("values").forEach(e -> values.add(text(e)));
            return values.toString();
        }
        if (v.has("kvlistValue")) {
            var map = new LinkedHashMap<String, String>();
            v.path("kvlistValue")
                    .path("values")
                    .forEach(kv -> map.put(kv.path("key").asString(""), text(kv.path("value"))));
            return map.toString();
        }
        return v.isValueNode() ? v.asString("") : "";
    }

    /** Hex in OTLP JSON; normalised to lowercase. */
    private static String id(JsonNode node) {
        String value = node.asString("");
        if (!value.isEmpty() && !value.matches("[0-9a-fA-F]+")) {
            throw new MalformedException("trace and span ids must be hex strings");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    /** 64-bit integers: JSON numbers or decimal strings. */
    private static long uint64(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) {
            return 0;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        try {
            return Long.parseUnsignedLong(node.asString(""));
        } catch (NumberFormatException e) {
            throw new MalformedException("invalid 64-bit integer: " + node.asString(""));
        }
    }

    private static int enumValue(JsonNode node, String prefix, List<String> names) {
        if (node.isNumber()) {
            return node.asInt();
        }
        String name = node.asString("").replaceFirst("^" + prefix, "");
        int index = names.indexOf(name);
        return Math.max(index, 0);
    }

    private static int severity(JsonNode node) {
        if (node.isNumber()) {
            return node.asInt();
        }
        // SEVERITY_NUMBER_WARN2 → 14: the base level's first number, plus the suffix minus one.
        String name = node.asString("").replaceFirst("^SEVERITY_NUMBER_", "");
        var bases = Map.of("TRACE", 1, "DEBUG", 5, "INFO", 9, "WARN", 13, "ERROR", 17, "FATAL", 21);
        for (var e : bases.entrySet()) {
            if (name.startsWith(e.getKey())) {
                String suffix = name.substring(e.getKey().length());
                return e.getValue() + (suffix.matches("[1-4]") ? Integer.parseInt(suffix) - 1 : 0);
            }
        }
        return 0;
    }
}
