package com.incidentradar.worker.notification;

import java.util.Arrays;
import java.util.List;

/**
 * Where one organization's notifications go.
 *
 * @param trusted          true for the platform's own settings (environment variables): their webhook may point
 *                         to a private address. An organization's webhook, typed in by its administrator, may not.
 * @param slackInteractive the organization configured its Slack app's signing secret: Slack messages get buttons
 */
record Channels(
        String webhookUrl,
        String webhookSecret,
        List<String> emails,
        boolean trusted,
        long organizationId,
        boolean slackInteractive) {

    static List<String> split(String emails) {
        if (emails == null || emails.isBlank()) {
            return List.of();
        }
        return Arrays.stream(emails.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    boolean webhookEnabled() {
        return webhookUrl != null && !webhookUrl.isBlank();
    }

    boolean signed() {
        return webhookSecret != null && !webhookSecret.isBlank();
    }
}
