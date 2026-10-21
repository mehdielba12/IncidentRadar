package com.incidentradar.worker.notification;

import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code incidentradar.notifications.*}: where incident notifications go. Every channel is optional. */
@ConfigurationProperties("incidentradar.notifications")
public record NotificationProperties(String webhookUrl, String webhookSecret, String emailTo, String emailFrom) {

    public boolean webhookEnabled() {
        return webhookUrl != null && !webhookUrl.isBlank();
    }

    public List<String> emailRecipients() {
        if (emailTo == null || emailTo.isBlank()) {
            return List.of();
        }
        return Arrays.stream(emailTo.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
