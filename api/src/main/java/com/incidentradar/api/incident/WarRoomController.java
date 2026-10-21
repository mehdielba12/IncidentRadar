package com.incidentradar.api.incident;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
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
 * The war room of an incident: a live chat between the people working on it, two roles (the incident commander who
 * decides, the communications lead who informs), and the updates published on the public status page. Everyone in
 * the organization reads it; developers and administrators write. New messages are pushed to the browsers (SSE).
 */
@RestController
@RequestMapping("/api/incidents/{id}/war-room")
public class WarRoomController {

    static final int MESSAGES = 300;

    public record Person(long id, String name) {}

    public record Message(long id, long authorId, String authorName, String text, Instant createdAt) {}

    public record StatusUpdate(long id, String status, String message, String authorName, Instant createdAt) {}

    public record WarRoom(
            Person commander,
            Person comms,
            List<Person> participants,
            List<Message> messages,
            List<StatusUpdate> updates) {}

    public record MessageRequest(@NotBlank @Size(max = 2000) String text) {}

    /** {@code null} leaves the role empty. */
    public record RolesRequest(Long commanderId, Long commsId) {}

    public record StatusUpdateRequest(
            @NotNull @Pattern(regexp = "INVESTIGATING|IDENTIFIED|MONITORING|RESOLVED")
            String status,

            @NotBlank @Size(max = 1000) String message) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;

    public WarRoomController(NamedParameterJdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public WarRoom get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        var params = owned(id, user);
        var roles = jdbc.queryForMap("""
                SELECT i.commander_id, c.full_name AS commander, i.comms_id, m.full_name AS comms
                FROM incidents i LEFT JOIN users c ON c.id = i.commander_id LEFT JOIN users m ON m.id = i.comms_id
                WHERE i.id = :id
                """, params);
        var messages = jdbc.query(
                """
                SELECT * FROM (
                    SELECT m.id, m.author_id, u.full_name, m.text, m.created_at
                    FROM incident_messages m JOIN users u ON u.id = m.author_id
                    WHERE m.incident_id = :id ORDER BY m.id DESC LIMIT :limit
                ) x ORDER BY id
                """,
                params.addValue("limit", MESSAGES),
                (rs, n) -> new Message(
                        rs.getLong("id"),
                        rs.getLong("author_id"),
                        rs.getString("full_name"),
                        rs.getString("text"),
                        rs.getTimestamp("created_at").toInstant()));
        var updates = jdbc.query(
                """
                SELECT s.id, s.status, s.message, u.full_name, s.created_at
                FROM status_updates s JOIN users u ON u.id = s.author_id
                WHERE s.incident_id = :id ORDER BY s.created_at DESC, s.id DESC
                """,
                params,
                (rs, n) -> new StatusUpdate(
                        rs.getLong("id"),
                        rs.getString("status"),
                        rs.getString("message"),
                        rs.getString("full_name"),
                        rs.getTimestamp("created_at").toInstant()));
        var participants = jdbc.query("""
                SELECT u.id, u.full_name FROM users u
                WHERE u.id IN (SELECT author_id FROM incident_messages WHERE incident_id = :id
                               UNION SELECT commander_id FROM incidents WHERE id = :id
                               UNION SELECT comms_id FROM incidents WHERE id = :id
                               UNION SELECT assignee_id FROM incidents WHERE id = :id)
                ORDER BY u.full_name
                """, params, (rs, n) -> new Person(rs.getLong("id"), rs.getString("full_name")));
        return new WarRoom(
                person(roles.get("commander_id"), roles.get("commander")),
                person(roles.get("comms_id"), roles.get("comms")),
                participants,
                messages,
                updates);
    }

    @PostMapping("/messages")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Message post(
            @PathVariable long id,
            @Valid @RequestBody MessageRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var params = owned(id, user)
                .addValue("author", user.id())
                .addValue("text", request.text().strip());
        return jdbc.queryForObject(
                """
                WITH m AS (INSERT INTO incident_messages (incident_id, author_id, text) VALUES (:id, :author, :text)
                           RETURNING id, author_id, text, created_at)
                SELECT m.*, u.full_name FROM m JOIN users u ON u.id = m.author_id
                """,
                params,
                (rs, n) -> new Message(
                        rs.getLong("id"),
                        rs.getLong("author_id"),
                        rs.getString("full_name"),
                        rs.getString("text"),
                        rs.getTimestamp("created_at").toInstant()));
    }

    /** Sets both roles; each change is recorded in the incident history. */
    @PutMapping("/roles")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public WarRoom roles(
            @PathVariable long id, @RequestBody RolesRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        var params = owned(id, user);
        var current =
                jdbc.queryForMap("SELECT commander_id, comms_id FROM incidents WHERE id = :id FOR UPDATE", params);
        change(id, user, "COMMANDER", (Long) current.get("commander_id"), request.commanderId(), "commander_id");
        change(id, user, "COMMS", (Long) current.get("comms_id"), request.commsId(), "comms_id");
        return get(id, user);
    }

    @PostMapping("/status-updates")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public StatusUpdate publish(
            @PathVariable long id,
            @Valid @RequestBody StatusUpdateRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var params = owned(id, user)
                .addValue("status", request.status())
                .addValue("message", request.message().strip())
                .addValue("author", user.id());
        var update = jdbc.queryForObject(
                """
                WITH s AS (INSERT INTO status_updates (incident_id, status, message, author_id)
                           VALUES (:id, :status, :message, :author) RETURNING *)
                SELECT s.id, s.status, s.message, u.full_name, s.created_at FROM s JOIN users u ON u.id = s.author_id
                """,
                params,
                (rs, n) -> new StatusUpdate(
                        rs.getLong("id"),
                        rs.getString("status"),
                        rs.getString("message"),
                        rs.getString("full_name"),
                        rs.getTimestamp("created_at").toInstant()));
        event(
                id,
                user.id(),
                "PUBLIC_UPDATE",
                Map.of("status", request.status(), "message", request.message().strip()));
        return update;
    }

    private void change(long id, AuthenticatedUser user, String role, Long current, Long wanted, String column) {
        if (java.util.Objects.equals(current, wanted)) {
            return;
        }
        String name = null;
        if (wanted != null) {
            var names = jdbc.queryForList(
                    """
                    SELECT full_name FROM users
                    WHERE id = :user AND organization_id = :org AND active AND role IN ('DEVELOPER', 'ADMIN')
                    """,
                    new MapSqlParameterSource("user", wanted).addValue("org", user.organizationId()),
                    String.class);
            if (names.isEmpty()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "A role goes to an active developer or administrator of the organization");
            }
            name = names.getFirst();
        }
        jdbc.update(
                "UPDATE incidents SET " + column + " = CAST(:user AS BIGINT) WHERE id = :id",
                new MapSqlParameterSource("user", wanted).addValue("id", id));
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("role", role);
        payload.put("name", name);
        event(id, user.id(), "ROLE_ASSIGNED", payload);
    }

    private void event(long incidentId, long authorId, String type, Map<String, Object> payload) {
        jdbc.update(
                "INSERT INTO incident_events (incident_id, type, author_id, payload) VALUES (:id, :type, :author, CAST(:payload AS jsonb))",
                new MapSqlParameterSource("id", incidentId)
                        .addValue("type", type)
                        .addValue("author", authorId)
                        .addValue("payload", json.writeValueAsString(payload)));
    }

    /** The incident of the user's organization, else 404 (as for any id that does not exist). */
    private MapSqlParameterSource owned(long id, AuthenticatedUser user) {
        var params = new MapSqlParameterSource("id", id).addValue("org", user.organizationId());
        boolean ours = !jdbc.queryForList(
                        "SELECT i.id FROM incidents i JOIN services s ON s.id = i.service_id WHERE i.id = :id AND s.organization_id = :org",
                        params,
                        Long.class)
                .isEmpty();
        if (!ours) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found");
        }
        return params;
    }

    private static Person person(Object id, Object name) {
        return id == null ? null : new Person(((Number) id).longValue(), (String) name);
    }
}
