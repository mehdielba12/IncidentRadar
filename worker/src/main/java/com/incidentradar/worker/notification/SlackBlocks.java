package com.incidentradar.worker.notification;

import java.util.List;
import java.util.Map;

/**
 * Slack Block Kit message of an incident, with two buttons. Their value names the organization and the incident;
 * the API trusts a click only if Slack signed it with that organization's signing secret.
 */
final class SlackBlocks {

    static final String TAKE = "incidentradar_take";
    static final String RESOLVE = "incidentradar_resolve";

    private SlackBlocks() {}

    static List<Map<String, Object>> incident(Notification n, long organizationId) {
        String value = organizationId + ":" + n.incidentId();
        return List.of(
                Map.of("type", "section", "text", Map.of("type", "mrkdwn", "text", n.text())),
                Map.of(
                        "type",
                        "actions",
                        "block_id",
                        "incident_" + n.incidentId(),
                        "elements",
                        List.of(
                                button(TAKE, "Prendre en charge", value, "primary"),
                                button(RESOLVE, "Résoudre", value, "danger"),
                                Map.of(
                                        "type",
                                        "button",
                                        "action_id",
                                        "incidentradar_open",
                                        "text",
                                        Map.of("type", "plain_text", "text", "Ouvrir"),
                                        "url",
                                        n.url()))));
    }

    private static Map<String, Object> button(String actionId, String label, String value, String style) {
        return Map.of(
                "type", "button",
                "action_id", actionId,
                "text", Map.of("type", "plain_text", "text", label),
                "value", value,
                "style", style);
    }
}
