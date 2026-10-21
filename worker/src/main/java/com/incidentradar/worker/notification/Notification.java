package com.incidentradar.worker.notification;

import java.time.Instant;

/** A notification ready to be delivered: one outbox row joined with its incident. */
public record Notification(
        long outboxId,
        String kind,
        int attempts,
        long incidentId,
        String title,
        String severity,
        String status,
        String serviceName,
        String ruleName,
        Instant firstDetectedAt,
        String url,
        String recipientEmail,
        String recipientName,
        Integer escalationLevel) {

    /** A notification addressed to one person (paging, escalation) rather than to the organization. */
    public boolean personal() {
        return recipientEmail != null;
    }

    public String subject() {
        String prefix = switch (kind) {
            case "OPENED" -> "Incident ouvert";
            case "RETURNED" -> "Problème de nouveau présent";
            case "RESOLVED" -> "Incident résolu";
            case "PAGED" -> "Astreinte : " + recipientName + " appelé(e) pour l'incident";
            case "ESCALATED" ->
                "Escalade niveau " + escalationLevel + " : " + recipientName + " appelé(e) pour l'incident";
            default -> kind;
        };
        return "[IncidentRadar] " + prefix + " #" + incidentId + " : " + title;
    }

    /** One-line text, readable as is in Slack, Teams or an email body. */
    public String text() {
        String icon = "RESOLVED".equals(kind) ? "✅" : personal() ? "📟" : "CRITICAL".equals(severity) ? "🔴" : "🟠";
        return icon + " " + subject().substring("[IncidentRadar] ".length()) + " — service " + serviceName
                + ", règle « " + ruleName + " » — " + url;
    }
}
