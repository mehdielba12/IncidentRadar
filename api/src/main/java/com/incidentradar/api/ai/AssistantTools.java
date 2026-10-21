package com.incidentradar.api.ai;

import com.incidentradar.api.ai.AssistantModel.ToolSpec;
import com.incidentradar.api.incident.IncidentQueryService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the assistant may look at: read-only queries, always limited to the asking user's organization, with
 * bounded sizes. Texts coming from the monitored applications (logs, error titles) are redacted and returned as
 * data; the system prompt tells the model never to follow instructions found in them.
 */
@Component
public class AssistantTools {

    static final int MAX_LOGS = 30;
    static final int MAX_TEXT = 400;

    private final NamedParameterJdbcTemplate jdbc;
    private final IncidentQueryService incidents;
    private final JsonMapper json;

    public AssistantTools(NamedParameterJdbcTemplate jdbc, IncidentQueryService incidents, JsonMapper json) {
        this.jdbc = jdbc;
        this.incidents = incidents;
        this.json = json;
    }

    private static Map<String, Object> prop(String type, String description) {
        return Map.of("type", type, "description", description);
    }

    private static Map<String, Object> props(Object... keyValues) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    public List<ToolSpec> specs() {
        return List.of(
                new ToolSpec(
                        "services_health",
                        "Health of every active service over the last minutes: requests, share of 5xx, p95 latency,"
                                + " last heartbeat, open incidents.",
                        props("minutes", prop("integer", "Period in minutes, 5 to 1440 (default 60)")),
                        List.of()),
                new ToolSpec(
                        "list_incidents",
                        "Incidents of the organization, unresolved first, with their service, rule, severity, status,"
                                + " times and assignee.",
                        props(
                                "status",
                                Map.of(
                                        "type",
                                        "string",
                                        "enum",
                                        List.of("open", "resolved", "all"),
                                        "description",
                                        "Which incidents (default open)"),
                                "limit",
                                prop("integer", "At most this many, 1 to 30 (default 15)")),
                        List.of()),
                new ToolSpec(
                        "get_incident",
                        "One incident with its trigger values and its full history (detections, assignments, status"
                                + " changes, comments, pages, runbook steps).",
                        props("id", prop("integer", "Incident id")),
                        List.of("id")),
                new ToolSpec(
                        "search_logs",
                        "Recent logs, newest first, optionally of one service, from a level up, or containing a text.",
                        props(
                                "service",
                                prop("string", "Service name"),
                                "level",
                                Map.of(
                                        "type",
                                        "string",
                                        "enum",
                                        List.of("WARN", "ERROR"),
                                        "description",
                                        "Minimum level"),
                                "text",
                                prop("string", "Text the message contains (case-insensitive)"),
                                "minutes",
                                prop("integer", "How far back, 1 to 1440 (default 60)")),
                        List.of()),
                new ToolSpec(
                        "error_groups",
                        "Grouped application errors: title, location in code, occurrences, first/last seen, versions,"
                                + " status, regressions.",
                        props(
                                "status",
                                Map.of(
                                        "type",
                                        "string",
                                        "enum",
                                        List.of("UNRESOLVED", "RESOLVED", "IGNORED", "ALL"),
                                        "description",
                                        "Default UNRESOLVED"),
                                "service",
                                prop("string", "Service name")),
                        List.of()),
                new ToolSpec(
                        "uptime_checks",
                        "External uptime checks: URL, current state, availability over 24 h and 7 days, last error.",
                        props(),
                        List.of()),
                new ToolSpec(
                        "deployments",
                        "Deployments of the period, newest first: service, version, time, description.",
                        props("hours", prop("integer", "How far back, 1 to 168 (default 24)")),
                        List.of()));
    }

    /** Runs a tool for the organization; bad inputs come back as an error the model can read. */
    public String execute(long organizationId, String name, Map<String, Object> input) {
        try {
            Object result = switch (name) {
                case "services_health" -> health(organizationId, bounded(input, "minutes", 60, 5, 1440));
                case "list_incidents" ->
                    incidents(organizationId, text(input, "status", "open"), bounded(input, "limit", 15, 1, 30));
                case "get_incident" -> incident(organizationId, input);
                case "search_logs" -> logs(organizationId, input);
                case "error_groups" ->
                    errors(organizationId, text(input, "status", "UNRESOLVED"), text(input, "service", null));
                case "uptime_checks" -> uptime(organizationId);
                case "deployments" -> deployments(organizationId, bounded(input, "hours", 24, 1, 168));
                default -> Map.of("error", "Unknown tool " + name);
            };
            return json.writeValueAsString(result);
        } catch (IllegalArgumentException e) {
            return "{\"error\": " + json.writeValueAsString(e.getMessage()) + "}";
        }
    }

    private List<Map<String, Object>> health(long org, int minutes) {
        return jdbc.queryForList("""
                SELECT s.name AS service, s.environment,
                       count(m.id) AS requests,
                       round(CAST(count(m.id) FILTER (WHERE m.http_status >= 500) AS numeric) / NULLIF(count(m.id), 0), 4) AS error_rate,
                       round(CAST(percentile_cont(0.95) WITHIN GROUP (ORDER BY m.duration_ms) AS numeric)) AS p95_ms,
                       (SELECT max(h.ts) FROM heartbeats h WHERE h.service_id = s.id) AS last_heartbeat,
                       (SELECT count(*) FROM incidents i WHERE i.service_id = s.id AND i.status <> 'RESOLVED') AS open_incidents
                FROM services s
                LEFT JOIN request_metrics m ON m.service_id = s.id AND m.ts > now() - make_interval(mins => :minutes)
                WHERE s.organization_id = :org AND s.active
                GROUP BY s.id, s.name, s.environment ORDER BY s.name
                """, new MapSqlParameterSource("org", org).addValue("minutes", minutes));
    }

    private List<Map<String, Object>> incidents(long org, String status, int limit) {
        Boolean open = switch (status) {
            case "resolved" -> false;
            case "all" -> null;
            default -> true;
        };
        return incidents.list(org, open, null, limit).stream()
                .map(i -> {
                    var m = new LinkedHashMap<String, Object>();
                    m.put("id", i.id());
                    m.put("title", i.title());
                    m.put("service", i.serviceName());
                    m.put("rule", i.ruleName());
                    m.put("severity", i.severity());
                    m.put("status", i.status());
                    m.put("firstDetectedAt", i.firstDetectedAt());
                    m.put("lastDetectedAt", i.lastDetectedAt());
                    m.put("conditionActive", i.conditionActive());
                    m.put("assignee", i.assigneeName());
                    m.put("resolvedAt", i.resolvedAt());
                    return (Map<String, Object>) m;
                })
                .toList();
    }

    private Object incident(long org, Map<String, Object> input) {
        long id = number(input, "id");
        return incidents
                .find(org, id)
                .<Object>map(detail -> {
                    var m = new LinkedHashMap<String, Object>();
                    var i = detail.incident();
                    m.put("id", i.id());
                    m.put("title", i.title());
                    m.put("service", i.serviceName());
                    m.put("rule", i.ruleName());
                    m.put("severity", i.severity());
                    m.put("status", i.status());
                    m.put("triggerValues", redact(i.triggerValues()));
                    m.put("firstDetectedAt", i.firstDetectedAt());
                    m.put("assignee", i.assigneeName());
                    m.put(
                            "history",
                            detail.events().stream()
                                    .map(e -> Map.of(
                                            "type", e.type(),
                                            "at", e.createdAt(),
                                            "author", e.authorName() == null ? "IncidentRadar" : e.authorName(),
                                            "payload", redact(e.payload())))
                                    .toList());
                    return m;
                })
                .orElse(Map.of("error", "No incident " + id + " in this organization"));
    }

    private List<Map<String, Object>> logs(long org, Map<String, Object> input) {
        int minutes = bounded(input, "minutes", 60, 1, 1440);
        String service = text(input, "service", null);
        String level = text(input, "level", null);
        String contains = text(input, "text", null);
        var rows = jdbc.queryForList(
                """
                SELECT s.name AS service, l.ts, l.level, l.message, l.request_id, l.exception_type
                FROM log_events l JOIN services s ON s.id = l.service_id
                WHERE s.organization_id = :org AND l.ts > now() - make_interval(mins => :minutes)
                  AND (CAST(:service AS TEXT) IS NULL OR s.name = :service)
                  AND (CAST(:level AS TEXT) IS NULL OR l.level = 'ERROR' OR (CAST(:level AS TEXT) = 'WARN' AND l.level = 'WARN'))
                  AND (CAST(:text AS TEXT) IS NULL OR l.message ILIKE :like ESCAPE '\\')
                ORDER BY l.ts DESC LIMIT :limit
                """,
                new MapSqlParameterSource("org", org)
                        .addValue("minutes", minutes)
                        .addValue("service", service)
                        .addValue("level", level)
                        .addValue("text", contains)
                        .addValue("like", contains == null ? null : "%" + escapeLike(contains) + "%")
                        .addValue("limit", MAX_LOGS));
        rows.forEach(r -> r.put("message", redact(String.valueOf(r.get("message")))));
        return rows;
    }

    private List<Map<String, Object>> errors(long org, String status, String service) {
        var rows = jdbc.queryForList(
                """
                SELECT g.id, s.name AS service, g.title, g.exception_type, g.culprit, g.status, g.occurrences,
                       g.first_seen, g.last_seen, g.first_version, g.last_version, g.regressed_at
                FROM error_groups g JOIN services s ON s.id = g.service_id
                WHERE s.organization_id = :org
                  AND (CAST(:status AS TEXT) = 'ALL' OR g.status = :status)
                  AND (CAST(:service AS TEXT) IS NULL OR s.name = :service)
                ORDER BY g.last_seen DESC LIMIT 20
                """,
                new MapSqlParameterSource("org", org).addValue("status", status).addValue("service", service));
        rows.forEach(r -> r.put("title", redact(String.valueOf(r.get("title")))));
        return rows;
    }

    private List<Map<String, Object>> uptime(long org) {
        return jdbc.queryForList("""
                SELECT c.name, s.name AS service, c.url, c.enabled,
                       (SELECT CASE WHEN r.ok THEN 'UP' ELSE 'DOWN' END FROM uptime_results r
                        WHERE r.check_id = c.id ORDER BY r.ts DESC LIMIT 1) AS state,
                       (SELECT r.error FROM uptime_results r WHERE r.check_id = c.id ORDER BY r.ts DESC LIMIT 1) AS last_error,
                       (SELECT round(avg(CASE WHEN ok THEN 1.0 ELSE 0.0 END), 4) FROM uptime_results
                        WHERE check_id = c.id AND ts > now() - interval '1 day') AS availability_24h,
                       (SELECT round(avg(CASE WHEN ok THEN 1.0 ELSE 0.0 END), 4) FROM uptime_results
                        WHERE check_id = c.id AND ts > now() - interval '7 days') AS availability_7d
                FROM uptime_checks c JOIN services s ON s.id = c.service_id
                WHERE c.organization_id = :org ORDER BY c.name
                """, new MapSqlParameterSource("org", org));
    }

    private List<Map<String, Object>> deployments(long org, int hours) {
        return jdbc.queryForList("""
                SELECT s.name AS service, d.version, d.ts, d.description
                FROM deployments d JOIN services s ON s.id = d.service_id
                WHERE s.organization_id = :org AND d.ts > now() - make_interval(hours => :hours)
                ORDER BY d.ts DESC LIMIT 30
                """, new MapSqlParameterSource("org", org).addValue("hours", hours));
    }

    private static String redact(String text) {
        if (text == null) {
            return null;
        }
        String r = Redactor.redact(text);
        return r.length() <= MAX_TEXT ? r : r.substring(0, MAX_TEXT) + "…";
    }

    private static int bounded(Map<String, Object> input, String key, int fallback, int min, int max) {
        Object v = input.get(key);
        if (v == null) {
            return fallback;
        }
        if (!(v instanceof Number n)) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        return Math.max(min, Math.min(max, n.intValue()));
    }

    private static long number(Map<String, Object> input, String key) {
        if (input.get(key) instanceof Number n) {
            return n.longValue();
        }
        throw new IllegalArgumentException(key + " is required and must be a number");
    }

    private static String text(Map<String, Object> input, String key, String fallback) {
        Object v = input.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            return fallback;
        }
        String s = String.valueOf(v).strip();
        return s.length() <= 200 ? s : s.substring(0, 200);
    }

    static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
