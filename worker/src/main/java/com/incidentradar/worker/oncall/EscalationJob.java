package com.incidentradar.worker.oncall;

import com.incidentradar.common.oncall.OnCallRotation;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pages the person on call when an incident opens, then escalates while nobody takes it in charge:
 *
 * <ol>
 *   <li>the person on call is paged as soon as the incident opens;
 *   <li>after the organization's delay without anyone taking it, the next person of the rotation;
 *   <li>after the same delay again, every administrator.
 * </ol>
 *
 * <p>Taking the incident in charge (assigning it, or moving it to "in progress") or resolving it stops the
 * escalation. Each step is a notification addressed to the person (email, and the organization's webhook) and an
 * entry in the incident history. Organizations without a rotation are left alone.
 */
@Component
public class EscalationJob {

    static final int LAST_LEVEL = 3;
    private static final long LOCK_ID = 7_314_002L;
    private static final Logger log = LoggerFactory.getLogger(EscalationJob.class);

    private record Candidate(long incidentId, int level, long organizationId, int rotationDays, Instant anchor) {}

    private record Person(long id, String name, String email) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public EscalationJob(NamedParameterJdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    @Scheduled(
            initialDelayString = "${incidentradar.worker.escalation-interval-ms:30000}",
            fixedDelayString = "${incidentradar.worker.escalation-interval-ms:30000}")
    public void run() {
        try {
            escalate(Instant.now());
        } catch (RuntimeException e) {
            log.error("Escalation failed", e);
        }
    }

    /** Returns how many incidents moved to their next level. */
    public int escalate(Instant now) {
        Integer moved = transaction.execute(status -> {
            Boolean locked = jdbc.getJdbcTemplate()
                    .queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, LOCK_ID);
            if (!Boolean.TRUE.equals(locked)) {
                return 0;
            }
            int count = 0;
            for (var candidate : candidates(now)) {
                if (escalate(candidate, now)) {
                    count++;
                }
            }
            return count;
        });
        return moved == null ? 0 : moved;
    }

    /** Untaken open incidents due for their first page, or for the next level once the delay has passed. */
    private List<Candidate> candidates(Instant now) {
        return jdbc.query(
                """
                SELECT i.id, i.escalation_level, s.organization_id, o.oncall_rotation_days, o.oncall_anchor
                FROM incidents i
                JOIN services s ON s.id = i.service_id
                JOIN organizations o ON o.id = s.organization_id
                WHERE i.status = 'OPEN' AND i.assignee_id IS NULL
                  AND EXISTS (SELECT 1 FROM oncall_members m WHERE m.organization_id = o.id)
                  AND (i.escalation_level = 0
                       OR (o.escalation_enabled AND i.escalation_level < :last
                           AND i.escalated_at <= CAST(:now AS timestamptz) - make_interval(mins => o.escalation_minutes)))
                ORDER BY i.id
                FOR UPDATE OF i SKIP LOCKED
                """,
                new MapSqlParameterSource("now", Timestamp.from(now)).addValue("last", LAST_LEVEL),
                (rs, n) -> new Candidate(
                        rs.getLong("id"),
                        rs.getInt("escalation_level"),
                        rs.getLong("organization_id"),
                        rs.getInt("oncall_rotation_days"),
                        rs.getTimestamp("oncall_anchor").toInstant()));
    }

    private boolean escalate(Candidate incident, Instant now) {
        var members = jdbc.query(
                """
                SELECT u.id, u.full_name, u.email FROM oncall_members m JOIN users u ON u.id = m.user_id
                WHERE m.organization_id = :org AND u.active ORDER BY m.position, u.id
                """,
                new MapSqlParameterSource("org", incident.organizationId()),
                (rs, n) -> new Person(rs.getLong("id"), rs.getString("full_name"), rs.getString("email")));
        if (members.isEmpty()) {
            return false;
        }
        int on = OnCallRotation.at(incident.anchor(), incident.rotationDays(), members.size(), now)
                .index();
        int level = incident.level() + 1;
        // A rotation of one person has no "next person": the second step goes to the administrators.
        if (level == 2 && members.size() == 1) {
            level = 3;
        }
        List<Person> recipients = switch (level) {
            case 1 -> List.of(members.get(on));
            case 2 -> List.of(members.get((on + 1) % members.size()));
            default -> admins(incident.organizationId());
        };
        String kind = level == 1 ? "PAGED" : "ESCALATED";
        for (var person : recipients) {
            jdbc.update(
                    """
                    INSERT INTO notification_outbox (incident_id, kind, recipient_email, recipient_name, escalation_level)
                    VALUES (:incident, :kind, :email, :name, :level)
                    """,
                    new MapSqlParameterSource()
                            .addValue("incident", incident.incidentId())
                            .addValue("kind", kind)
                            .addValue("email", person.email())
                            .addValue("name", person.name())
                            .addValue("level", level));
        }
        var names = new ArrayList<String>();
        recipients.forEach(p -> names.add(p.name()));
        jdbc.update(
                """
                INSERT INTO incident_events (incident_id, type, payload, created_at)
                VALUES (:incident, :kind, json_build_object('level', CAST(:level AS INT), 'names', CAST(:names AS TEXT)), :now)
                """,
                new MapSqlParameterSource()
                        .addValue("incident", incident.incidentId())
                        .addValue("kind", kind)
                        .addValue("level", level)
                        .addValue("names", String.join(", ", names))
                        .addValue("now", Timestamp.from(now)));
        jdbc.update(
                "UPDATE incidents SET escalation_level = :level, escalated_at = :now WHERE id = :incident",
                new MapSqlParameterSource()
                        .addValue("level", level)
                        .addValue("now", Timestamp.from(now))
                        .addValue("incident", incident.incidentId()));
        log.info("Incident {}: {} level {} ({})", incident.incidentId(), kind, level, String.join(", ", names));
        return true;
    }

    private List<Person> admins(long organizationId) {
        return jdbc.query(
                "SELECT id, full_name, email FROM users WHERE organization_id = :org AND active AND role = 'ADMIN'"
                        + " ORDER BY id",
                new MapSqlParameterSource("org", organizationId),
                (rs, n) -> new Person(rs.getLong("id"), rs.getString("full_name"), rs.getString("email")));
    }
}
