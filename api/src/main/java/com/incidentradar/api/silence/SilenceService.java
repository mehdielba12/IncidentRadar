package com.incidentradar.api.silence;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.service.MonitoredServiceService;
import com.incidentradar.common.incident.RuleType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Silences (maintenance windows): while one is active, the worker opens no incident for the services and rules it
 * covers. "Now" is always the database's clock, as when the worker checks them.
 */
@Service
public class SilenceService {

    /** At most 30 days: a longer silence is better done by disabling the service or the rule. */
    static final Duration MAX_LENGTH = Duration.ofDays(30);

    public record Silence(
            long id,
            Long serviceId,
            String serviceName,
            RuleType ruleType,
            Instant startsAt,
            Instant endsAt,
            String reason,
            String createdBy,
            Instant cancelledAt,
            String state) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final MonitoredServiceService services;

    public SilenceService(NamedParameterJdbcTemplate jdbc, MonitoredServiceService services) {
        this.jdbc = jdbc;
        this.services = services;
    }

    /** Active and upcoming silences, then those of the last 7 days. */
    @Transactional(readOnly = true)
    public List<Silence> list(long organizationId) {
        return jdbc.query(SELECT + """
                 WHERE x.organization_id = :org AND (x.ends_at > now() - interval '7 days')
                 ORDER BY (x.cancelled_at IS NULL AND x.ends_at > now()) DESC, x.starts_at DESC
                 LIMIT 100
                """, new MapSqlParameterSource("org", organizationId), (rs, n) -> map(rs));
    }

    /**
     * @param serviceId null for every service of the organization
     * @param ruleType null for every rule
     * @param startsAt null to start now
     */
    @Transactional
    public Silence create(
            AuthenticatedUser user,
            Long serviceId,
            RuleType ruleType,
            Instant startsAt,
            int durationMinutes,
            String reason) {
        if (serviceId != null) {
            services.requireService(user.organizationId(), serviceId);
        }
        if (startsAt != null && startsAt.isAfter(Instant.now().plus(MAX_LENGTH))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A silence starts within 30 days");
        }
        long id = jdbc.queryForObject(
                """
                WITH t AS (SELECT GREATEST(COALESCE(CAST(:start AS timestamptz), now()), now()) AS starts_at)
                INSERT INTO silences (organization_id, service_id, rule_type, starts_at, ends_at, reason, created_by)
                SELECT :org, :service, :rule, t.starts_at, t.starts_at + make_interval(mins => :minutes), :reason, :user
                FROM t RETURNING id
                """,
                new MapSqlParameterSource()
                        .addValue("org", user.organizationId())
                        .addValue("service", serviceId)
                        .addValue("rule", ruleType == null ? null : ruleType.name())
                        .addValue("start", startsAt == null ? null : Timestamp.from(startsAt))
                        .addValue("minutes", durationMinutes)
                        .addValue("reason", reason == null ? "" : reason.strip())
                        .addValue("user", user.id()),
                Long.class);
        return find(user.organizationId(), id);
    }

    /** Ends a silence now (or cancels one that has not started). */
    @Transactional
    public Silence cancel(long organizationId, long id) {
        int updated = jdbc.update("""
                UPDATE silences SET cancelled_at = now()
                WHERE id = :id AND organization_id = :org AND cancelled_at IS NULL AND ends_at > now()
                """, new MapSqlParameterSource("id", id).addValue("org", organizationId));
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No active or upcoming silence with this id");
        }
        return find(organizationId, id);
    }

    private static final String SELECT = """
            SELECT x.id, x.service_id, s.name AS service_name, x.rule_type, x.starts_at, x.ends_at, x.reason,
                   u.full_name AS created_by, x.cancelled_at,
                   CASE WHEN x.cancelled_at IS NOT NULL THEN 'CANCELLED'
                        WHEN x.ends_at <= now() THEN 'ENDED'
                        WHEN x.starts_at > now() THEN 'SCHEDULED'
                        ELSE 'ACTIVE' END AS state
            FROM silences x
            LEFT JOIN services s ON s.id = x.service_id
            JOIN users u ON u.id = x.created_by
            """;

    private Silence find(long organizationId, long id) {
        return jdbc.queryForObject(
                SELECT + " WHERE x.id = :id AND x.organization_id = :org",
                new MapSqlParameterSource("id", id).addValue("org", organizationId),
                (rs, n) -> map(rs));
    }

    private static Silence map(ResultSet rs) throws SQLException {
        String rule = rs.getString("rule_type");
        Timestamp cancelled = rs.getTimestamp("cancelled_at");
        return new Silence(
                rs.getLong("id"),
                (Long) rs.getObject("service_id"),
                rs.getString("service_name"),
                rule == null ? null : RuleType.valueOf(rule),
                rs.getTimestamp("starts_at").toInstant(),
                rs.getTimestamp("ends_at").toInstant(),
                rs.getString("reason"),
                rs.getString("created_by"),
                cancelled == null ? null : cancelled.toInstant(),
                rs.getString("state"));
    }
}
