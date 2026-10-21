package com.incidentradar.client;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** One event waiting to be sent. The id is assigned here, so a resent batch is deduplicated by the server. */
final class Event {

    private final Map<String, Object> fields = new LinkedHashMap<>();

    private Event(String type, Instant timestamp) {
        fields.put("type", type);
        fields.put("eventId", UUID.randomUUID().toString());
        fields.put("timestamp", timestamp.toString());
    }

    static Event log(Instant at, String level, String message, String requestId) {
        return log(at, level, message, requestId, null, null);
    }

    static Event log(
            Instant at, String level, String message, String requestId, String exceptionType, String stackTrace) {
        var e = new Event("log", at);
        e.fields.put("level", level);
        e.fields.put("message", message);
        if (requestId != null) {
            e.fields.put("requestId", requestId);
        }
        if (exceptionType != null) {
            e.fields.put("exceptionType", exceptionType);
        }
        if (stackTrace != null) {
            e.fields.put("stackTrace", stackTrace);
        }
        return e;
    }

    static Event request(Instant at, String route, int status, long durationMs, String requestId) {
        var e = new Event("request", at);
        e.fields.put("route", route);
        e.fields.put("status", status);
        e.fields.put("durationMs", durationMs);
        if (requestId != null) {
            e.fields.put("requestId", requestId);
        }
        return e;
    }

    static Event metric(Instant at, String name, double value) {
        var e = new Event("metric", at);
        e.fields.put("name", name);
        e.fields.put("value", value);
        return e;
    }

    static Event heartbeat(Instant at) {
        return new Event("heartbeat", at);
    }

    static Event deployment(Instant at, String version, String description) {
        var e = new Event("deployment", at);
        e.fields.put("version", version);
        if (description != null) {
            e.fields.put("description", description);
        }
        return e;
    }

    void writeJson(StringBuilder out) {
        out.append('{');
        boolean first = true;
        for (var entry : fields.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            Json.string(out, entry.getKey());
            out.append(':');
            if (entry.getValue() instanceof Number n) {
                out.append(n);
            } else {
                Json.string(out, String.valueOf(entry.getValue()));
            }
        }
        out.append('}');
    }
}
