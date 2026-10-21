package com.incidentradar.api.dashboard;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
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
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Custom dashboards, shared by the organization: everyone reads them, developers and administrators compose them. A
 * dashboard only stores its layout; each widget reads its data from the usual endpoints, scoped to the organization.
 */
@RestController
@RequestMapping("/api/dashboards")
public class DashboardController {

    static final int MAX_DASHBOARDS = 50;
    static final Set<String> SERVICE_METRICS = Set.of("requests", "errorRate", "p95");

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

    public record DashboardRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @Size(max = 24) List<@Valid @NotNull Widget> widgets) {}

    public record Summary(long id, String name, int widgetCount, String createdBy, Instant updatedAt) {}

    public record Dashboard(
            long id, String name, List<Widget> widgets, String createdBy, Instant createdAt, Instant updatedAt) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;

    public DashboardController(NamedParameterJdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping
    public List<Summary> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return jdbc.query(
                """
                SELECT d.id, d.name, jsonb_array_length(d.widgets) AS widget_count, u.full_name, d.updated_at
                FROM dashboards d LEFT JOIN users u ON u.id = d.created_by
                WHERE d.organization_id = :org ORDER BY lower(d.name), d.id
                """,
                new MapSqlParameterSource("org", user.organizationId()),
                (rs, n) -> new Summary(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getInt("widget_count"),
                        rs.getString("full_name"),
                        rs.getTimestamp("updated_at").toInstant()));
    }

    @GetMapping("/{id}")
    public Dashboard get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        var rows = jdbc.query(
                """
                SELECT d.*, u.full_name FROM dashboards d LEFT JOIN users u ON u.id = d.created_by
                WHERE d.id = :id AND d.organization_id = :org
                """,
                new MapSqlParameterSource("id", id).addValue("org", user.organizationId()),
                (rs, n) -> new Dashboard(
                        rs.getLong("id"),
                        rs.getString("name"),
                        List.of(json.readValue(rs.getString("widgets"), Widget[].class)),
                        rs.getString("full_name"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Dashboard not found");
        }
        return rows.getFirst();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Dashboard create(
            @Valid @RequestBody DashboardRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        var params = params(request, user);
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM dashboards WHERE organization_id = :org", params, Integer.class);
        if (count != null && count >= MAX_DASHBOARDS) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "At most " + MAX_DASHBOARDS + " dashboards per organization");
        }
        long id = jdbc.queryForObject("""
                INSERT INTO dashboards (organization_id, name, widgets, created_by)
                VALUES (:org, :name, CAST(:widgets AS jsonb), :user) RETURNING id
                """, params, Long.class);
        return get(id, user);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Dashboard update(
            @PathVariable long id,
            @Valid @RequestBody DashboardRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        int updated = jdbc.update("""
                UPDATE dashboards SET name = :name, widgets = CAST(:widgets AS jsonb), updated_at = now()
                WHERE id = :id AND organization_id = :org
                """, params(request, user).addValue("id", id));
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Dashboard not found");
        }
        return get(id, user);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public void delete(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        int deleted = jdbc.update(
                "DELETE FROM dashboards WHERE id = :id AND organization_id = :org",
                new MapSqlParameterSource("id", id).addValue("org", user.organizationId()));
        if (deleted == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Dashboard not found");
        }
    }

    /** The insert or update parameters, once the widgets are checked against what they need. */
    private MapSqlParameterSource params(DashboardRequest request, AuthenticatedUser user) {
        Set<String> ids = new HashSet<>();
        Set<Long> services = new HashSet<>();
        for (Widget w : request.widgets()) {
            if (!ids.add(w.id())) {
                throw badRequest("Duplicate widget id " + w.id());
            }
            boolean needsService =
                    Set.of("SERVICE_CHART", "BUSINESS_METRIC", "SLO").contains(w.type());
            if (needsService && w.serviceId() == null) {
                throw badRequest(w.type() + " needs a service");
            }
            if (w.type().equals("SERVICE_CHART") && !SERVICE_METRICS.contains(Objects.toString(w.metric()))) {
                throw badRequest("SERVICE_CHART metric must be one of " + SERVICE_METRICS);
            }
            if (w.type().equals("BUSINESS_METRIC")
                    && (w.metric() == null || w.metric().isBlank())) {
                throw badRequest("BUSINESS_METRIC needs a metric name");
            }
            if (w.type().equals("NOTE") && (w.text() == null || w.text().isBlank())) {
                throw badRequest("NOTE needs a text");
            }
            if (w.serviceId() != null) {
                services.add(w.serviceId());
            }
        }
        var params = new MapSqlParameterSource("org", user.organizationId())
                .addValue("user", user.id())
                .addValue("name", request.name().strip())
                .addValue("widgets", json.writeValueAsString(request.widgets()));
        if (!services.isEmpty()) {
            Integer known = jdbc.queryForObject(
                    "SELECT count(*) FROM services WHERE organization_id = :org AND id IN (:services)",
                    new MapSqlParameterSource("org", user.organizationId()).addValue("services", services),
                    Integer.class);
            if (known == null || known != services.size()) {
                throw badRequest("Unknown service");
            }
        }
        return params;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
