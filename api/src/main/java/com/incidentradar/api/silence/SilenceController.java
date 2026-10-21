package com.incidentradar.api.silence;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.common.incident.RuleType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Silences (maintenance windows): while one is active, the worker opens no incident for the services and rules it
 * covers. Everyone sees them; developers and administrators create and end them.
 */
@RestController
@RequestMapping("/api/silences")
public class SilenceController {

    /** At most 30 days: a longer silence is better done by disabling the service or the rule. */
    static final Duration MAX_LENGTH = Duration.ofDays(30);

    /**
     * @param serviceId null for every service of the organization
     * @param ruleType  null for every rule
     * @param startsAt  null to start now
     */
    public record SilenceRequest(
            Long serviceId,
            RuleType ruleType,
            Instant startsAt,
            @Min(5) @Max(43_200) int durationMinutes,
            @Size(max = 300) String reason) {}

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

    public SilenceController(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Active and upcoming silences, then those of the last 7 days. */
    @GetMapping
    @Transactional(readOnly = true)
    public List<Silence> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return jdbc.query(SELECT + """
                 WHERE x.organization_id = :org AND (x.ends_at > now() - interval '7 days')
                 ORDER BY (x.cancelled_at IS NULL AND x.ends_at > now()) DESC, x.starts_at DESC
                 LIMIT 100
                """, new MapSqlParameterSource("org", user.organizationId()), (rs, n) -> map(rs));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Silence create(@Valid @RequestBody SilenceRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        if (request.serviceId() != null
                && jdbc.queryForList(
                                "SELECT id FROM services WHERE id = :id AND organization_id = :org",
                                new MapSqlParameterSource("id", request.serviceId())
                                        .addValue("org", user.organizationId()),
                                Long.class)
                        .isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
        }
        Instant now = Instant.now();
        if (request.startsAt() != null && request.startsAt().isAfter(now.plus(MAX_LENGTH))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A silence starts within 30 days");
        }
        // The database's clock decides "now", as it does when the worker checks silences.
        long id = jdbc.queryForObject(
                """
                WITH t AS (SELECT GREATEST(COALESCE(CAST(:start AS timestamptz), now()), now()) AS starts_at)
                INSERT INTO silences (organization_id, service_id, rule_type, starts_at, ends_at, reason, created_by)
                SELECT :org, :service, :rule, t.starts_at, t.starts_at + make_interval(mins => :minutes), :reason, :user
                FROM t RETURNING id
                """,
                new MapSqlParameterSource()
                        .addValue("org", user.organizationId())
                        .addValue("service", request.serviceId())
                        .addValue(
                                "rule",
                                request.ruleType() == null
                                        ? null
                                        : request.ruleType().name())
                        .addValue("start", request.startsAt() == null ? null : Timestamp.from(request.startsAt()))
                        .addValue("minutes", request.durationMinutes())
                        .addValue(
                                "reason",
                                request.reason() == null ? "" : request.reason().strip())
                        .addValue("user", user.id()),
                Long.class);
        return find(user.organizationId(), id);
    }

    /** Ends a silence now (or cancels one that has not started). */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    @Transactional
    public Silence cancel(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        int updated = jdbc.update("""
                UPDATE silences SET cancelled_at = now()
                WHERE id = :id AND organization_id = :org AND cancelled_at IS NULL AND ends_at > now()
                """, new MapSqlParameterSource("id", id).addValue("org", user.organizationId()));
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No active or upcoming silence with this id");
        }
        return find(user.organizationId(), id);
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
