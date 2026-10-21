package com.incidentradar.worker.rules;

import com.incidentradar.common.incident.AlertRule;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The silences (maintenance windows) active at an instant, read once per evaluation pass. */
@Component
public class Silences {

    /** {@code serviceId} or {@code ruleType} null: every service, every rule. */
    record Active(long organizationId, Long serviceId, String ruleType) {

        boolean covers(AlertRule rule, long service) {
            return organizationId == rule.getOrganizationId()
                    && (serviceId == null || serviceId == service)
                    && (ruleType == null || ruleType.equals(rule.getType().name()));
        }
    }

    /** What is silenced during one evaluation pass. */
    public record Snapshot(List<Active> active) {

        public boolean silenced(AlertRule rule, long serviceId) {
            return active.stream().anyMatch(s -> s.covers(rule, serviceId));
        }
    }

    private final JdbcTemplate jdbc;

    public Silences(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Snapshot at(Instant now) {
        return new Snapshot(jdbc.query(
                """
                SELECT organization_id, service_id, rule_type FROM silences
                WHERE cancelled_at IS NULL AND starts_at <= ? AND ends_at > ?
                """,
                (rs, n) -> new Active(
                        rs.getLong("organization_id"), (Long) rs.getObject("service_id"), rs.getString("rule_type")),
                Timestamp.from(now),
                Timestamp.from(now)));
    }
}
