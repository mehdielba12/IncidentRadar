package com.incidentradar.api.audit;

import com.incidentradar.api.apikey.ApiKeyService.KeyPrincipal;
import com.incidentradar.api.auth.AuthenticatedUser;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Writes and reads the audit log: who changed what, when and from where (never the request body). */
@Service
public class AuditService {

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

    /** One change, as the interceptor saw it. */
    public record Change(String method, String route, Map<String, String> pathVariables, int status, String address) {}

    /**
     * @param actor "USER:12" or "API_KEY:3", or null for everyone
     * @param resource first segment of the route after /api ("rules", "services"…), or null
     */
    public record Filter(String actor, String resource, Instant from, Instant to) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;

    public AuditService(NamedParameterJdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Records a change by a user, or by one of their API keys ({@code key} not null). */
    public void record(AuthenticatedUser user, KeyPrincipal key, Change change) {
        jdbc.update(
                """
                INSERT INTO audit_log (organization_id, actor_kind, actor_id, actor_name, method, route, path_variables,
                                       status, address)
                SELECT :org, :kind, :actor, COALESCE(CAST(:keyName AS TEXT), u.full_name), :method, :route,
                       CAST(:variables AS jsonb), :status, :address
                FROM users u WHERE u.id = :user
                """,
                new MapSqlParameterSource("org", user.organizationId())
                        .addValue("user", user.id())
                        .addValue("kind", key == null ? "USER" : "API_KEY")
                        .addValue("actor", key == null ? user.id() : key.keyId())
                        .addValue("keyName", key == null ? null : key.keyName())
                        .addValue("method", change.method())
                        .addValue("route", change.route())
                        .addValue(
                                "variables",
                                json.writeValueAsString(
                                        change.pathVariables() == null ? Map.of() : change.pathVariables()))
                        .addValue("status", change.status())
                        .addValue("address", change.address()));
    }

    /** Newest first, with every person or key that appears in the log (for the filter). */
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public Page search(long organizationId, Filter filter, int page, int size) {
        String kind = null;
        Long actorId = null;
        String actor = filter.actor();
        if (actor != null && actor.contains(":")) {
            kind = actor.substring(0, actor.indexOf(':'));
            try {
                actorId = Long.parseLong(actor.substring(actor.indexOf(':') + 1));
            } catch (NumberFormatException e) {
                kind = null;
            }
        }
        String resource = filter.resource();
        var params = new MapSqlParameterSource("org", organizationId)
                .addValue("kind", kind)
                .addValue("actor", actorId)
                .addValue("resource", resource == null || resource.isBlank() ? null : "/api/" + resource.strip() + "%")
                .addValue("from", filter.from() == null ? null : Timestamp.from(filter.from()))
                .addValue("to", filter.to() == null ? null : Timestamp.from(filter.to()))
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
}
