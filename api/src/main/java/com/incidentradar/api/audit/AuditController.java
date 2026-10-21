package com.incidentradar.api.audit;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

/** The organization's audit log, for its administrators: newest first, filtered by person, resource and period. */
@RestController
@RequestMapping("/api/audit")
@PreAuthorize("hasRole('ADMIN')")
@Validated
public class AuditController {

    public record Entry(
            long id,
            Instant at,
            String actorKind,
            Long actorId,
            String actorName,
            String method,
            String route,
            Map<String, Object> pathVariables,
            int status,
            String address) {}

    public record Page(List<Entry> items, long total, int page, int size, List<Actor> actors) {}

    public record Actor(String kind, Long id, String name) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;

    public AuditController(NamedParameterJdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * @param actor    "USER:12" or "API_KEY:3"
     * @param resource first segment of the route after /api ("rules", "services"…)
     */
    @GetMapping
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public Page list(
            @RequestParam(required = false) @Size(max = 40) String actor,
            @RequestParam(required = false) @Size(max = 40) String resource,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size,
            @AuthenticationPrincipal AuthenticatedUser user) {
        String kind = null;
        Long actorId = null;
        if (actor != null && actor.contains(":")) {
            kind = actor.substring(0, actor.indexOf(':'));
            try {
                actorId = Long.parseLong(actor.substring(actor.indexOf(':') + 1));
            } catch (NumberFormatException e) {
                kind = null;
            }
        }
        var params = new MapSqlParameterSource("org", user.organizationId())
                .addValue("kind", kind)
                .addValue("actor", actorId)
                .addValue("resource", resource == null || resource.isBlank() ? null : "/api/" + resource.strip() + "%")
                .addValue("from", from == null ? null : Timestamp.from(from))
                .addValue("to", to == null ? null : Timestamp.from(to))
                .addValue("limit", size)
                .addValue("offset", page * size);
        String where = """
                 WHERE organization_id = :org
                   AND (CAST(:kind AS TEXT) IS NULL OR (actor_kind = :kind AND actor_id = :actor))
                   AND (CAST(:resource AS TEXT) IS NULL OR route LIKE :resource)
                   AND (CAST(:from AS timestamptz) IS NULL OR created_at >= :from)
                   AND (CAST(:to AS timestamptz) IS NULL OR created_at < :to)
                """;
        long total = jdbc.queryForObject("SELECT count(*) FROM audit_log" + where, params, Long.class);
        var items = jdbc.query(
                "SELECT * FROM audit_log" + where + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset",
                params,
                (rs, n) -> new Entry(
                        rs.getLong("id"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getString("actor_kind"),
                        (Long) rs.getObject("actor_id"),
                        rs.getString("actor_name"),
                        rs.getString("method"),
                        rs.getString("route"),
                        json.readValue(rs.getString("path_variables"), Map.class),
                        rs.getInt("status"),
                        rs.getString("address")));
        var actors = jdbc.query(
                """
                SELECT DISTINCT ON (actor_kind, actor_id) actor_kind, actor_id, actor_name FROM audit_log
                WHERE organization_id = :org ORDER BY actor_kind, actor_id, created_at DESC
                """,
                params,
                (rs, n) -> new Actor(
                        rs.getString("actor_kind"), (Long) rs.getObject("actor_id"), rs.getString("actor_name")));
        return new Page(items, total, page, size, actors);
    }

    /** Registers the interceptor that writes the log. */
    @Configuration(proxyBeanMethods = false)
    static class Registration implements WebMvcConfigurer {
        private final AuditInterceptor interceptor;

        Registration(AuditInterceptor interceptor) {
            this.interceptor = interceptor;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(interceptor).addPathPatterns("/api/**");
        }
    }
}
