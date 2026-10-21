package com.incidentradar.api.oncall;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.common.oncall.OnCallRotation;
import com.incidentradar.common.organization.OrganizationRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The organization's on-call rotation and escalation policy. Everyone sees who is on call; administrators set
 * the rotation. The worker pages and escalates (EscalationJob).
 */
@RestController
@RequestMapping("/api/oncall")
public class OnCallController {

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

    /** {@code memberIds} in rotation order: developers and administrators of the organization. */
    public record OnCallRequest(
            @Min(1) @Max(28) int rotationDays,
            @NotNull Instant anchor,
            boolean escalationEnabled,
            @Min(1) @Max(240) int escalationMinutes,
            @NotNull @Size(max = 50) List<Long> memberIds) {}

    static final int UPCOMING = 8;

    private final NamedParameterJdbcTemplate jdbc;
    private final OrganizationRepository organizations;

    public OnCallController(NamedParameterJdbcTemplate jdbc, OrganizationRepository organizations) {
        this.jdbc = jdbc;
        this.organizations = organizations;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public OnCall get(@AuthenticationPrincipal AuthenticatedUser user) {
        var organization = organizations.findById(user.organizationId()).orElseThrow();
        var members = jdbc.query(
                """
                SELECT u.id, u.full_name, u.email FROM oncall_members m JOIN users u ON u.id = m.user_id
                WHERE m.organization_id = :org AND u.active ORDER BY m.position, u.id
                """,
                new MapSqlParameterSource("org", user.organizationId()),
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

    @PutMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public OnCall update(@Valid @RequestBody OnCallRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        var ids = request.memberIds();
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A person appears twice in the rotation");
        }
        if (!ids.isEmpty()) {
            long eligible = jdbc.queryForObject(
                    """
                    SELECT count(*) FROM users
                    WHERE id IN (:ids) AND organization_id = :org AND active AND role IN ('DEVELOPER', 'ADMIN')
                    """, new MapSqlParameterSource("ids", ids).addValue("org", admin.organizationId()), Long.class);
            if (eligible != ids.size()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "On-call members must be active developers or administrators of the organization");
            }
        }
        var organization = organizations.findById(admin.organizationId()).orElseThrow();
        organization.setOnCall(
                request.rotationDays(), request.anchor(), request.escalationEnabled(), request.escalationMinutes());
        jdbc.update(
                "DELETE FROM oncall_members WHERE organization_id = :org",
                new MapSqlParameterSource("org", admin.organizationId()));
        for (int i = 0; i < ids.size(); i++) {
            jdbc.update(
                    "INSERT INTO oncall_members (organization_id, user_id, position) VALUES (:org, :user, :position)",
                    new MapSqlParameterSource("org", admin.organizationId())
                            .addValue("user", ids.get(i))
                            .addValue("position", i));
        }
        organizations.flush();
        return get(admin);
    }
}
