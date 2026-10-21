package com.incidentradar.api.incident;

import com.incidentradar.api.incident.IncidentDtos.IncidentDetail;
import com.incidentradar.api.incident.IncidentDtos.IncidentEvent;
import com.incidentradar.api.incident.IncidentDtos.IncidentSummary;
import com.incidentradar.api.incident.IncidentDtos.OpenCount;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class IncidentQueryService {

    private static final String SELECT = """
            SELECT i.id, i.title, i.status, i.severity, i.service_id, s.name AS service_name,
                   r.type AS rule_type, r.name AS rule_name, i.rule_id, i.first_detected_at, i.last_detected_at,
                   i.detection_count, i.condition_active, CAST(i.trigger_values AS TEXT) AS trigger_values,
                   i.assignee_id, u.full_name AS assignee_name, i.resolved_at
            FROM incidents i
            JOIN services s ON s.id = i.service_id
            JOIN alert_rules r ON r.id = i.rule_id
            LEFT JOIN users u ON u.id = i.assignee_id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public IncidentQueryService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param open when true, only unresolved incidents; when false, only resolved ones; null for all
     */
    public List<IncidentSummary> list(long organizationId, Boolean open, Long serviceId, int limit) {
        var params = new MapSqlParameterSource().addValue("limit", limit).addValue("organizationId", organizationId);
        var where = new StringBuilder(" WHERE s.organization_id = :organizationId");
        if (open != null) {
            where.append(open ? " AND i.status <> 'RESOLVED'" : " AND i.status = 'RESOLVED'");
        }
        if (serviceId != null) {
            where.append(" AND i.service_id = :serviceId");
            params.addValue("serviceId", serviceId);
        }
        // Unresolved first, critical first, most recent first.
        return jdbc.query(
                SELECT + where
                        + " ORDER BY (i.status = 'RESOLVED'), (i.severity <> 'CRITICAL'), i.last_detected_at DESC"
                        + " LIMIT :limit",
                params,
                (rs, n) -> summary(rs));
    }

    /** A developer or administrator who can be assigned an incident. */
    public record Assignee(long id, String fullName, String role) {}

    /** Whether the incident exists in this organization (another organization's incidents are never revealed). */
    public boolean exists(long organizationId, long id) {
        return !jdbc.queryForList(
                        "SELECT i.id FROM incidents i JOIN services s ON s.id = i.service_id"
                                + " WHERE i.id = :id AND s.organization_id = :org",
                        new MapSqlParameterSource("id", id).addValue("org", organizationId),
                        Long.class)
                .isEmpty();
    }

    /** The active developers and administrators of the organization, by name. */
    public List<Assignee> assignees(long organizationId) {
        return jdbc.query(
                """
                SELECT id, full_name, role FROM users
                WHERE active AND role IN ('DEVELOPER', 'ADMIN') AND organization_id = :organizationId
                ORDER BY full_name
                """,
                new MapSqlParameterSource("organizationId", organizationId),
                (rs, n) -> new Assignee(rs.getLong(1), rs.getString(2), rs.getString(3)));
    }

    /** Empty for an incident of another organization: its existence is not revealed. */
    public Optional<IncidentDetail> find(long organizationId, long id) {
        var params = new MapSqlParameterSource("id", id).addValue("organizationId", organizationId);
        return jdbc
                .query(
                        SELECT + " WHERE i.id = :id AND s.organization_id = :organizationId",
                        params,
                        (rs, n) -> summary(rs))
                .stream()
                .findFirst()
                .map(incident -> new IncidentDetail(
                        incident,
                        jdbc.query(
                                """
                        SELECT e.id, e.type, e.author_id, u.full_name, CAST(e.payload AS TEXT) AS payload, e.created_at
                        FROM incident_events e LEFT JOIN users u ON u.id = e.author_id
                        WHERE e.incident_id = :id
                        ORDER BY e.created_at, e.id
                        """,
                                params,
                                (rs, n) -> new IncidentEvent(
                                        rs.getLong("id"),
                                        rs.getString("type"),
                                        (Long) rs.getObject("author_id"),
                                        rs.getString("full_name"),
                                        rs.getString("payload"),
                                        rs.getTimestamp("created_at").toInstant()))));
    }

    public OpenCount openCount(long organizationId) {
        return jdbc.queryForObject(
                """
                SELECT count(*) AS open, count(*) FILTER (WHERE i.severity = 'CRITICAL') AS critical
                FROM incidents i JOIN services s ON s.id = i.service_id
                WHERE i.status <> 'RESOLVED' AND s.organization_id = :organizationId
                """,
                new MapSqlParameterSource("organizationId", organizationId),
                (rs, n) -> new OpenCount(rs.getLong("open"), rs.getLong("critical")));
    }

    private static IncidentSummary summary(ResultSet rs) throws SQLException {
        return new IncidentSummary(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getString("status"),
                rs.getString("severity"),
                rs.getLong("service_id"),
                rs.getString("service_name"),
                rs.getString("rule_type"),
                rs.getString("rule_name"),
                rs.getLong("rule_id"),
                instant(rs.getTimestamp("first_detected_at")),
                instant(rs.getTimestamp("last_detected_at")),
                rs.getInt("detection_count"),
                rs.getBoolean("condition_active"),
                rs.getString("trigger_values"),
                (Long) rs.getObject("assignee_id"),
                rs.getString("assignee_name"),
                instant(rs.getTimestamp("resolved_at")));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
