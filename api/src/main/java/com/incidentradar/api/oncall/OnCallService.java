package com.incidentradar.api.oncall;

import com.incidentradar.common.oncall.OnCallRotation;
import com.incidentradar.common.organization.OrganizationRepository;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The organization's on-call rotation and escalation policy: who is on call now and next, and who may be. The worker
 * pages and escalates (EscalationJob).
 */
@Service
public class OnCallService {

    public record Member(long userId, String fullName, String email) {}

    public record Shift(long userId, String fullName, Instant from, Instant to) {}

    /**
     * @param current  null without members
     * @param upcoming the current shift and the next ones
     */
    public record OnCall(
            int rotationDays,
            Instant anchor,
            boolean escalationEnabled,
            int escalationMinutes,
            List<Member> members,
            Shift current,
            List<Shift> upcoming) {}

    static final int UPCOMING = 8;

    private final NamedParameterJdbcTemplate jdbc;
    private final OrganizationRepository organizations;

    public OnCallService(NamedParameterJdbcTemplate jdbc, OrganizationRepository organizations) {
        this.jdbc = jdbc;
        this.organizations = organizations;
    }

    @Transactional(readOnly = true)
    public OnCall get(long organizationId) {
        var organization = organizations.findById(organizationId).orElseThrow();
        var members = jdbc.query(
                """
                SELECT u.id, u.full_name, u.email FROM oncall_members m JOIN users u ON u.id = m.user_id
                WHERE m.organization_id = :org AND u.active ORDER BY m.position, u.id
                """,
                new MapSqlParameterSource("org", organizationId),
                (rs, n) -> new Member(rs.getLong("id"), rs.getString("full_name"), rs.getString("email")));
        List<Shift> upcoming = members.isEmpty()
                ? List.of()
                : OnCallRotation.upcoming(
                                organization.getOncallAnchor(),
                                organization.getOncallRotationDays(),
                                members.size(),
                                Instant.now(),
                                UPCOMING)
                        .stream()
                        .map(s -> {
                            var m = members.get(s.index());
                            return new Shift(m.userId(), m.fullName(), s.from(), s.to());
                        })
                        .toList();
        return new OnCall(
                organization.getOncallRotationDays(),
                organization.getOncallAnchor(),
                organization.isEscalationEnabled(),
                organization.getEscalationMinutes(),
                members,
                upcoming.isEmpty() ? null : upcoming.getFirst(),
                upcoming);
    }

    /** {@code memberIds} in rotation order: active developers and administrators of the organization. */
    @Transactional
    public OnCall update(
            long organizationId,
            int rotationDays,
            Instant anchor,
            boolean escalationEnabled,
            int escalationMinutes,
            List<Long> memberIds) {
        if (new HashSet<>(memberIds).size() != memberIds.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A person appears twice in the rotation");
        }
        if (!memberIds.isEmpty()) {
            long eligible = jdbc.queryForObject(
                    """
                    SELECT count(*) FROM users
                    WHERE id IN (:ids) AND organization_id = :org AND active AND role IN ('DEVELOPER', 'ADMIN')
                    """, new MapSqlParameterSource("ids", memberIds).addValue("org", organizationId), Long.class);
            if (eligible != memberIds.size()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "On-call members must be active developers or administrators of the organization");
            }
        }
        var organization = organizations.findById(organizationId).orElseThrow();
        organization.setOnCall(rotationDays, anchor, escalationEnabled, escalationMinutes);
        jdbc.update(
                "DELETE FROM oncall_members WHERE organization_id = :org",
                new MapSqlParameterSource("org", organizationId));
        for (int i = 0; i < memberIds.size(); i++) {
            jdbc.update(
                    "INSERT INTO oncall_members (organization_id, user_id, position) VALUES (:org, :user, :position)",
                    new MapSqlParameterSource("org", organizationId)
                            .addValue("user", memberIds.get(i))
                            .addValue("position", i));
        }
        organizations.flush();
        return get(organizationId);
    }
}
