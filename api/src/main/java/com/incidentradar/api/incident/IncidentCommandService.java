package com.incidentradar.api.incident;

import java.util.Map;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Actions people take on an incident. Every change is recorded as an incident event with its
 * author and time. The incident row is locked during a change, so concurrent actions (or the worker
 * updating the same incident) are applied one after the other.
 *
 * <p>Lifecycle: OPEN → IN_PROGRESS → RESOLVED, or OPEN → RESOLVED. A resolved incident is never
 * reopened: if the problem returns, the worker opens a new incident.
 */
@Service
public class IncidentCommandService {

    public enum TargetStatus {
        IN_PROGRESS,
        RESOLVED
    }

    private final NamedParameterJdbcTemplate jdbc;

    public IncidentCommandService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Assigns the incident (to the actor when {@code assigneeId} is null) and starts work on it. */
    @Transactional
    public void assign(long incidentId, Long assigneeId, long actorId) {
        String status = lockUnresolved(incidentId);
        long assignee = assigneeId != null ? assigneeId : actorId;
        var assigneeName = jdbc.query(
                """
                SELECT u.full_name FROM users u
                WHERE u.id = :id AND u.active AND u.role IN ('DEVELOPER', 'ADMIN')
                  AND u.organization_id = (SELECT s.organization_id FROM incidents i JOIN services s ON s.id = i.service_id
                                           WHERE i.id = :incidentId)
                """,
                new MapSqlParameterSource("id", assignee).addValue("incidentId", incidentId),
                (rs, n) -> rs.getString(1));
        if (assigneeName.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "The assignee must be an active developer or administrator");
        }

        jdbc.update(
                "UPDATE incidents SET assignee_id = :assignee WHERE id = :id",
                new MapSqlParameterSource().addValue("assignee", assignee).addValue("id", incidentId));
        addEvent(
                incidentId,
                "ASSIGNED",
                actorId,
                "json_build_object('assigneeId', CAST(:assigneeId AS BIGINT), 'assigneeName', CAST(:assigneeName AS TEXT))",
                Map.of("assigneeId", assignee, "assigneeName", assigneeName.getFirst()));
        if ("OPEN".equals(status)) {
            setStatus(incidentId, status, "IN_PROGRESS", actorId);
        }
    }

    @Transactional
    public void comment(long incidentId, String text, long actorId) {
        // Comments stay possible after resolution (post-mortem notes).
        if (jdbc.query(
                        "SELECT 1 FROM incidents WHERE id = :id FOR UPDATE",
                        new MapSqlParameterSource("id", incidentId),
                        (rs, n) -> 1)
                .isEmpty()) {
            throw notFound();
        }
        addEvent(
                incidentId,
                "COMMENTED",
                actorId,
                "json_build_object('text', CAST(:text AS TEXT))",
                Map.of("text", text.strip()));
    }

    /** Records a runbook step checked or unchecked, with the step's text as it was at that moment. */
    @Transactional
    public void runbookStep(long incidentId, int step, boolean done, long actorId) {
        var runbook = jdbc.queryForList("""
                SELECT r.runbook FROM incidents i JOIN alert_rules r ON r.id = i.rule_id WHERE i.id = :id FOR UPDATE OF i
                """, new MapSqlParameterSource("id", incidentId), String.class);
        if (runbook.isEmpty()) {
            throw notFound();
        }
        var steps = runbook.getFirst()
                .lines()
                .map(String::strip)
                .filter(l -> !l.isEmpty())
                .toList();
        if (step >= steps.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The runbook has no step " + step);
        }
        addEvent(
                incidentId,
                "RUNBOOK_STEP",
                actorId,
                "json_build_object('step', CAST(:step AS INT), 'done', CAST(:done AS BOOLEAN), 'text', CAST(:text AS TEXT))",
                Map.of("step", step, "done", done, "text", steps.get(step)));
    }

    /**
     * A status change made from Slack: no IncidentRadar account behind it, so the event names the Slack user.
     * Taking it in charge only moves an open incident to "in progress"; resolving notifies as usual.
     */
    @Transactional
    public String fromSlack(long incidentId, boolean resolve, String slackUser) {
        String current;
        try {
            current = jdbc.queryForObject(
                    "SELECT status FROM incidents WHERE id = :id FOR UPDATE",
                    new MapSqlParameterSource("id", incidentId),
                    String.class);
        } catch (EmptyResultDataAccessException e) {
            throw notFound();
        }
        String target = resolve ? "RESOLVED" : "IN_PROGRESS";
        if ("RESOLVED".equals(current) || current.equals(target)) {
            return current;
        }
        jdbc.update("""
                UPDATE incidents SET status = :to,
                    resolved_at = CASE WHEN :to = 'RESOLVED' THEN now() END
                WHERE id = :id
                """, new MapSqlParameterSource("to", target).addValue("id", incidentId));
        jdbc.update(
                """
                INSERT INTO incident_events (incident_id, type, author_id, payload)
                VALUES (:id, 'STATUS_CHANGED', NULL,
                        json_build_object('from', CAST(:from AS TEXT), 'to', CAST(:to AS TEXT), 'via', 'slack',
                                          'slackUser', CAST(:user AS TEXT)))
                """,
                new MapSqlParameterSource("id", incidentId)
                        .addValue("from", current)
                        .addValue("to", target)
                        .addValue("user", slackUser));
        if (resolve) {
            jdbc.update(
                    "INSERT INTO notification_outbox (incident_id, kind) VALUES (:id, 'RESOLVED')",
                    new MapSqlParameterSource("id", incidentId));
        }
        return target;
    }

    /** Moves the incident forward, with an optional comment explaining why. */
    @Transactional
    public void changeStatus(long incidentId, TargetStatus target, String comment, long actorId) {
        String current = lockUnresolved(incidentId);
        if (comment != null && !comment.isBlank()) {
            addEvent(
                    incidentId,
                    "COMMENTED",
                    actorId,
                    "json_build_object('text', CAST(:text AS TEXT))",
                    Map.of("text", comment.strip()));
        }
        if (!current.equals(target.name())) {
            setStatus(incidentId, current, target.name(), actorId);
        }
    }

    private void setStatus(long incidentId, String from, String to, long actorId) {
        jdbc.update(
                """
                UPDATE incidents
                SET status = :to,
                    resolved_at = CASE WHEN :to = 'RESOLVED' THEN now() END,
                    resolved_by = CASE WHEN :to = 'RESOLVED' THEN CAST(:actor AS BIGINT) END
                WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("to", to)
                        .addValue("actor", actorId)
                        .addValue("id", incidentId));
        addEvent(
                incidentId,
                "STATUS_CHANGED",
                actorId,
                "json_build_object('from', CAST(:from AS TEXT), 'to', CAST(:to AS TEXT))",
                Map.of("from", from, "to", to));
        if ("RESOLVED".equals(to)) {
            // Transactional outbox: the worker delivers it (webhook, email) with retries.
            jdbc.update(
                    "INSERT INTO notification_outbox (incident_id, kind) VALUES (:id, 'RESOLVED')",
                    new MapSqlParameterSource("id", incidentId));
        }
    }

    /** Locks the incident row and returns its status; 404 if missing, 409 if already resolved. */
    private String lockUnresolved(long incidentId) {
        String status;
        try {
            status = jdbc.queryForObject(
                    "SELECT status FROM incidents WHERE id = :id FOR UPDATE",
                    new MapSqlParameterSource("id", incidentId),
                    String.class);
        } catch (EmptyResultDataAccessException e) {
            throw notFound();
        }
        if ("RESOLVED".equals(status)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This incident is resolved. If the problem returns, a new incident is opened.");
        }
        return status;
    }

    /**
     * Inserts an event. The payload is built by PostgreSQL ({@code json_build_object}) from bound
     * parameters, so user text is never concatenated into JSON or SQL.
     */
    private void addEvent(long incidentId, String type, long authorId, String payloadSql, Map<String, ?> payload) {
        var params = new MapSqlParameterSource(payload)
                .addValue("incidentId", incidentId)
                .addValue("type", type)
                .addValue("authorId", authorId);
        jdbc.update(
                "INSERT INTO incident_events (incident_id, type, author_id, payload)"
                        + " VALUES (:incidentId, :type, :authorId, " + payloadSql + ")",
                params);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found");
    }
}
