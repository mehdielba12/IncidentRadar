package com.incidentradar.worker.rules;

import com.incidentradar.common.incident.AlertRule;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Opens or enriches incidents. Must run inside a transaction.
 *
 * <p>Event types written here: {@code DETECTED} (incident opened), {@code CONDITION_CLEARED}
 * (condition no longer satisfied, incident still open until someone resolves it) and
 * {@code CONDITION_RETURNED}. Repeated detections update the incident without flooding its history.
 */
@Component
public class IncidentRecorder {

    private final NamedParameterJdbcTemplate jdbc;

    public IncidentRecorder(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public enum Outcome {
        OPENED,
        UPDATED,
        RETURNED
    }

    public Outcome record(AlertRule rule, Detection detection, Instant now) {
        var params = new MapSqlParameterSource()
                .addValue("serviceId", detection.serviceId())
                .addValue("ruleId", rule.getId())
                .addValue("now", Timestamp.from(now))
                .addValue("values", detection.triggerValues())
                .addValue("title", title(rule, detection.serviceName()))
                .addValue("severity", rule.getSeverity().name());

        // Usual case first: the incident is already open. (Inserting first would consume a sequence
        // value on every evaluation, leaving gaps in the incident numbers.)
        var existing = findOpen(params);
        if (existing.isEmpty()) {
            // The partial unique index makes this insert a no-op if another worker opened the
            // incident in the meantime; we then update that one.
            List<Long> inserted = jdbc.queryForList("""
                    INSERT INTO incidents (service_id, rule_id, title, severity, first_detected_at, last_detected_at,
                                           trigger_values)
                    VALUES (:serviceId, :ruleId, :title, :severity, :now, :now, CAST(:values AS jsonb))
                    ON CONFLICT (service_id, rule_id) WHERE status <> 'RESOLVED' DO NOTHING
                    RETURNING id
                    """, params, Long.class);
            if (!inserted.isEmpty()) {
                addEvent(inserted.getFirst(), "DETECTED", detection.triggerValues(), now);
                notify(inserted.getFirst(), "OPENED");
                return Outcome.OPENED;
            }
            existing = findOpen(params);
        }

        long incidentId = ((Number) existing.getFirst().get("id")).longValue();
        boolean wasActive = (Boolean) existing.getFirst().get("condition_active");
        jdbc.update("""
                UPDATE incidents
                SET last_detected_at = :now, detection_count = detection_count + 1,
                    trigger_values = CAST(:values AS jsonb), condition_active = TRUE
                WHERE id = :id
                """, params.addValue("id", incidentId));
        if (!wasActive) {
            addEvent(incidentId, "CONDITION_RETURNED", detection.triggerValues(), now);
            notify(incidentId, "RETURNED");
            return Outcome.RETURNED;
        }
        return Outcome.UPDATED;
    }

    private List<Map<String, Object>> findOpen(MapSqlParameterSource params) {
        return jdbc.queryForList("""
                SELECT id, condition_active FROM incidents
                WHERE service_id = :serviceId AND rule_id = :ruleId AND status <> 'RESOLVED'
                FOR UPDATE
                """, params);
    }

    /** Marks open incidents of this rule whose condition is no longer satisfied. Returns how many. */
    public int clearOthers(AlertRule rule, Collection<Long> stillDetectedServiceIds, Instant now) {
        var params = new MapSqlParameterSource()
                .addValue("ruleId", rule.getId())
                // A PostgreSQL array literal: NamedParameterJdbcTemplate would expand a Java array into a list.
                .addValue(
                        "detected",
                        "{"
                                + String.join(
                                        ",",
                                        stillDetectedServiceIds.stream()
                                                .map(String::valueOf)
                                                .toList()) + "}");
        List<Long> cleared = jdbc.queryForList("""
                UPDATE incidents SET condition_active = FALSE
                WHERE rule_id = :ruleId AND status <> 'RESOLVED' AND condition_active
                  AND NOT (service_id = ANY (CAST(:detected AS BIGINT[])))
                RETURNING id
                """, params, Long.class);
        cleared.forEach(id -> addEvent(id, "CONDITION_CLEARED", "{}", now));
        return cleared.size();
    }

    /** Queued in the same transaction as the incident change; delivered later by NotificationSender. */
    private void notify(long incidentId, String kind) {
        jdbc.update(
                "INSERT INTO notification_outbox (incident_id, kind) VALUES (:id, :kind)",
                new MapSqlParameterSource().addValue("id", incidentId).addValue("kind", kind));
    }

    private void addEvent(long incidentId, String type, String payload, Instant at) {
        jdbc.update(
                "INSERT INTO incident_events (incident_id, type, payload, created_at)"
                        + " VALUES (:id, :type, CAST(:payload AS jsonb), :at)",
                new MapSqlParameterSource()
                        .addValue("id", incidentId)
                        .addValue("type", type)
                        .addValue("payload", payload)
                        .addValue("at", Timestamp.from(at)));
    }

    static String title(AlertRule rule, String serviceName) {
        return switch (rule.getType()) {
            case HIGH_ERROR_RATE -> "Taux d'erreurs 5xx élevé sur " + serviceName;
            case HIGH_LATENCY -> "Latence p95 élevée sur " + serviceName;
            case SILENT_SERVICE -> "Aucun heartbeat reçu de " + serviceName;
            case ANOMALY -> "Comportement inhabituel sur " + serviceName;
            case SLO_BURN -> "Budget d'erreurs consommé trop vite sur " + serviceName;
            case UPTIME -> serviceName + " ne répond plus aux vérifications externes";
            case CUSTOM -> rule.getName() + " sur " + serviceName;
        };
    }
}
