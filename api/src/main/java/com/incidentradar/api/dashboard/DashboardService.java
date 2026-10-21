package com.incidentradar.api.dashboard;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Custom dashboards of an organization. A dashboard only stores its layout; each widget reads its data from the usual
 * endpoints, scoped to the organization, so a dashboard never shows more than its reader may see.
 */
@Service
public class DashboardService {

    static final int MAX_DASHBOARDS = 50;
    static final Set<String> SERVICE_METRICS = Set.of("requests", "errorRate", "p95");
    private static final Set<String> NEEDS_SERVICE = Set.of("SERVICE_CHART", "BUSINESS_METRIC", "SLO");

    /**
     * @param id chosen by the client, stable across edits (React key)
     * @param serviceId required by SERVICE_CHART, BUSINESS_METRIC and SLO, a filter for INCIDENTS and UPTIME
     * @param metric requests, errorRate or p95 for SERVICE_CHART; the metric name for BUSINESS_METRIC
     * @param text the Markdown of a NOTE
     * @param width in thirds of the row
     */
    public record Widget(
            @NotBlank @Size(max = 40) @Pattern(regexp = "[A-Za-z0-9_-]+")
            String id,

            @NotNull @Pattern(regexp = "SERVICE_CHART|BUSINESS_METRIC|INCIDENTS|UPTIME|SLO|NOTE")
            String type,

            @Size(max = 100) String title,
            Long serviceId,
            @Size(max = 100) String metric,
            @Size(max = 2000) String text,
            @Min(1) @Max(3) int width) {}

    public record Summary(long id, String name, int widgetCount, String createdBy, Instant updatedAt) {}

    public record Dashboard(
            long id, String name, List<Widget> widgets, String createdBy, Instant createdAt, Instant updatedAt) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;

    public DashboardService(NamedParameterJdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<Summary> list(long organizationId) {
        return jdbc.query(
                """
                SELECT d.id, d.name, jsonb_array_length(d.widgets) AS widget_count, u.full_name, d.updated_at
                FROM dashboards d LEFT JOIN users u ON u.id = d.created_by
                WHERE d.organization_id = :org ORDER BY lower(d.name), d.id
                """,
                new MapSqlParameterSource("org", organizationId),
                (rs, n) -> new Summary(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getInt("widget_count"),
                        rs.getString("full_name"),
                        rs.getTimestamp("updated_at").toInstant()));
    }

    public Dashboard get(long organizationId, long id) {
        var rows = jdbc.query(
                """
                SELECT d.*, u.full_name FROM dashboards d LEFT JOIN users u ON u.id = d.created_by
                WHERE d.id = :id AND d.organization_id = :org
                """,
                new MapSqlParameterSource("id", id).addValue("org", organizationId),
                (rs, n) -> new Dashboard(
                        rs.getLong("id"),
                        rs.getString("name"),
                        List.of(json.readValue(rs.getString("widgets"), Widget[].class)),
                        rs.getString("full_name"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()));
        if (rows.isEmpty()) {
            throw notFound();
        }
        return rows.getFirst();
    }

    @Transactional
    public Dashboard create(AuthenticatedUser user, String name, List<Widget> widgets) {
        var params = params(user, name, widgets);
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM dashboards WHERE organization_id = :org", params, Integer.class);
        if (count != null && count >= MAX_DASHBOARDS) {
            throw badRequest("At most " + MAX_DASHBOARDS + " dashboards per organization");
        }
        long id = jdbc.queryForObject("""
                INSERT INTO dashboards (organization_id, name, widgets, created_by)
                VALUES (:org, :name, CAST(:widgets AS jsonb), :user) RETURNING id
                """, params, Long.class);
        return get(user.organizationId(), id);
    }

    @Transactional
    public Dashboard update(AuthenticatedUser user, long id, String name, List<Widget> widgets) {
        int updated = jdbc.update("""
                UPDATE dashboards SET name = :name, widgets = CAST(:widgets AS jsonb), updated_at = now()
                WHERE id = :id AND organization_id = :org
                """, params(user, name, widgets).addValue("id", id));
        if (updated == 0) {
            throw notFound();
        }
        return get(user.organizationId(), id);
    }

    public void delete(long organizationId, long id) {
        int deleted = jdbc.update(
                "DELETE FROM dashboards WHERE id = :id AND organization_id = :org",
                new MapSqlParameterSource("id", id).addValue("org", organizationId));
        if (deleted == 0) {
            throw notFound();
        }
    }

    /** The insert or update parameters, once the widgets are checked against what they need. */
    private MapSqlParameterSource params(AuthenticatedUser user, String name, List<Widget> widgets) {
        Set<String> ids = new HashSet<>();
        Set<Long> services = new HashSet<>();
        for (Widget w : widgets) {
            check(w);
            if (!ids.add(w.id())) {
                throw badRequest("Duplicate widget id " + w.id());
            }
            if (w.serviceId() != null) {
                services.add(w.serviceId());
            }
        }
        if (!services.isEmpty()) {
            Integer known = jdbc.queryForObject(
                    "SELECT count(*) FROM services WHERE organization_id = :org AND id IN (:services)",
                    new MapSqlParameterSource("org", user.organizationId()).addValue("services", services),
                    Integer.class);
            if (known == null || known != services.size()) {
                throw badRequest("Unknown service");
            }
        }
        return new MapSqlParameterSource("org", user.organizationId())
                .addValue("user", user.id())
                .addValue("name", name.strip())
                .addValue("widgets", json.writeValueAsString(widgets));
    }

    /** What each kind of widget cannot do without. */
    private static void check(Widget w) {
        if (NEEDS_SERVICE.contains(w.type()) && w.serviceId() == null) {
            throw badRequest(w.type() + " needs a service");
        }
        switch (w.type()) {
            case "SERVICE_CHART" -> {
                if (!SERVICE_METRICS.contains(Objects.toString(w.metric()))) {
                    throw badRequest("SERVICE_CHART metric must be one of " + SERVICE_METRICS);
                }
            }
            case "BUSINESS_METRIC" -> {
                if (w.metric() == null || w.metric().isBlank()) {
                    throw badRequest("BUSINESS_METRIC needs a metric name");
                }
            }
            case "NOTE" -> {
                if (w.text() == null || w.text().isBlank()) {
                    throw badRequest("NOTE needs a text");
                }
            }
            default -> {}
        }
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Dashboard not found");
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
