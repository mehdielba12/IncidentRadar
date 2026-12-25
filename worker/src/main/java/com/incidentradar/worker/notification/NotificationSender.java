package com.incidentradar.worker.notification;

import com.incidentradar.common.organization.Organization;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delivers the notifications of the outbox, one at a time, with retries.
 *
 * <p>Each row is claimed with {@code FOR UPDATE SKIP LOCKED}, so several workers never send the same
 * notification twice. A failed delivery is retried with exponential backoff (30 s, 1 min, 2 min…,
 * at most 1 h between attempts) and abandoned after {@value #MAX_ATTEMPTS} attempts, the error being
 * kept on the row. The webhook and the email are independent: one failing never holds back the other, and a
 * retry only repeats the one that failed.
 *
 * <p>Each organization sets its own webhook and recipients. The settings of the environment
 * ({@code incidentradar.notifications.*}) are the platform operator's: they serve the default organization
 * when it has set none.
 */
@Component
public class NotificationSender {

    static final int MAX_ATTEMPTS = 8;
    private static final Logger log = LoggerFactory.getLogger(NotificationSender.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final NotificationProperties properties;
    private final ObjectProvider<JavaMailSender> mail;
    /** Spring creates a mail sender even for an empty SMTP_HOST: without a host, email is off. */
    private final String smtpHost;

    private final JsonMapper json;
    private final String publicUrl;
    private final boolean allowPrivateWebhooks;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public NotificationSender(
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            NotificationProperties properties,
            ObjectProvider<JavaMailSender> mail,
            @Value("${spring.mail.host:}") String smtpHost,
            JsonMapper json,
            @Value("${incidentradar.public-url:http://localhost:3000}") String publicUrl,
            @Value("${incidentradar.notifications.allow-private-webhooks:false}") boolean allowPrivateWebhooks) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.properties = properties;
        this.mail = mail;
        this.smtpHost = smtpHost;
        this.json = json;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
        this.allowPrivateWebhooks = allowPrivateWebhooks;
    }

    @Scheduled(initialDelay = 5_000, fixedDelayString = "${incidentradar.notifications.poll-ms:5000}")
    public void run() {
        try {
            deliverPending();
        } catch (RuntimeException e) {
            log.error("Notification delivery failed", e);
        }
    }

    /** Delivers every notification that is due. Returns how many were processed. */
    public int deliverPending() {
        int processed = 0;
        while (processed < 100 && Boolean.TRUE.equals(transaction.execute(status -> deliverOne()))) {
            processed++;
        }
        return processed;
    }

    /** A due notification, and the channels an earlier attempt already delivered. */
    private record Pending(Notification notification, boolean webhookSent, boolean emailSent) {}

    @FunctionalInterface
    private interface Delivery {
        /** Returns whether the channel is configured, hence used. */
        boolean send() throws Exception;
    }

    private boolean deliverOne() {
        Optional<Pending> next = jdbc
                .query(
                        """
                SELECT o.id, o.kind, o.attempts, i.id AS incident_id, i.title, i.severity, i.status,
                       s.name AS service_name, r.name AS rule_name, i.first_detected_at,
                       o.recipient_email, o.recipient_name, o.escalation_level,
                       o.webhook_sent_at IS NOT NULL AS webhook_sent, o.email_sent_at IS NOT NULL AS email_sent
                FROM notification_outbox o
                JOIN incidents i ON i.id = o.incident_id
                JOIN services s ON s.id = i.service_id
                JOIN alert_rules r ON r.id = i.rule_id
                WHERE o.sent_at IS NULL AND o.attempts < ? AND o.next_attempt_at <= now()
                ORDER BY o.id
                LIMIT 1
                FOR UPDATE OF o SKIP LOCKED
                """,
                        (rs, n) -> {
                            var notification = new Notification(
                                    rs.getLong("id"),
                                    rs.getString("kind"),
                                    rs.getInt("attempts"),
                                    rs.getLong("incident_id"),
                                    rs.getString("title"),
                                    rs.getString("severity"),
                                    rs.getString("status"),
                                    rs.getString("service_name"),
                                    rs.getString("rule_name"),
                                    rs.getTimestamp("first_detected_at").toInstant(),
                                    publicUrl + "/incidents/" + rs.getLong("incident_id"),
                                    rs.getString("recipient_email"),
                                    rs.getString("recipient_name"),
                                    (Integer) rs.getObject("escalation_level"));
                            return new Pending(
                                    notification, rs.getBoolean("webhook_sent"), rs.getBoolean("email_sent"));
                        },
                        MAX_ATTEMPTS)
                .stream()
                .findFirst();
        if (next.isEmpty()) {
            return false;
        }
        var pending = next.get();
        var notification = pending.notification();
        try {
            var channels = channels(notification.incidentId());
            var failures = new ArrayList<Exception>();
            boolean delivered = deliver(
                    pending.webhookSent(),
                    () -> sendWebhook(notification, channels),
                    "webhook_sent_at",
                    notification.outboxId(),
                    failures);
            delivered |= deliver(
                    pending.emailSent(),
                    () -> sendEmail(notification, channels),
                    "email_sent_at",
                    notification.outboxId(),
                    failures);
            if (!failures.isEmpty()) {
                throw failures.getFirst();
            }
            jdbc.update(
                    "UPDATE notification_outbox SET sent_at = now(), attempts = attempts + 1, last_error = ?"
                            + " WHERE id = ?",
                    delivered ? null : "no channel configured",
                    notification.outboxId());
        } catch (Exception e) {
            int attempts = notification.attempts() + 1;
            long backoffSeconds = Math.min(3600, 30L << Math.min(attempts - 1, 7));
            String error = e.getClass().getSimpleName() + ": " + e.getMessage();
            jdbc.update(
                    "UPDATE notification_outbox SET attempts = ?, last_error = ?, next_attempt_at = ? WHERE id = ?",
                    attempts,
                    error.length() > 500 ? error.substring(0, 500) : error,
                    Timestamp.from(Instant.now().plusSeconds(backoffSeconds)),
                    notification.outboxId());
            log.warn(
                    "Notification {} failed (attempt {}/{}): {}",
                    notification.outboxId(),
                    attempts,
                    MAX_ATTEMPTS,
                    error);
        }
        return true;
    }

    /**
     * Delivers one channel unless an earlier attempt did. A failure is collected rather than thrown, so the other
     * channel still gets its turn. The column name is one of the two constants above, never input.
     */
    private boolean deliver(
            boolean alreadySent, Delivery delivery, String sentColumn, long outboxId, List<Exception> failures) {
        if (alreadySent) {
            return true;
        }
        try {
            if (!delivery.send()) {
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failures.add(e);
            return false;
        } catch (Exception e) {
            failures.add(e);
            return false;
        }
        jdbc.update("UPDATE notification_outbox SET " + sentColumn + " = now() WHERE id = ?", outboxId);
        return true;
    }

    /** The incident's organization's channels, or the platform's for the default organization. */
    private Channels channels(long incidentId) {
        var row = jdbc.queryForMap("""
                SELECT o.id, o.webhook_url, o.webhook_secret, o.notify_emails, o.slack_signing_secret
                FROM incidents i JOIN services s ON s.id = i.service_id JOIN organizations o ON o.id = s.organization_id
                WHERE i.id = ?
                """, incidentId);
        String url = (String) row.get("webhook_url");
        String secret = (String) row.get("webhook_secret");
        var emails = Channels.split((String) row.get("notify_emails"));
        long organizationId = ((Number) row.get("id")).longValue();
        boolean slack = row.get("slack_signing_secret") != null;
        if (organizationId == Organization.DEFAULT_ID && (url == null || url.isBlank()) && emails.isEmpty()) {
            return new Channels(
                    properties.webhookUrl(),
                    properties.webhookSecret(),
                    properties.emailRecipients(),
                    true,
                    organizationId,
                    slack);
        }
        return new Channels(url, secret, emails, false, organizationId, slack);
    }

    private boolean sendWebhook(Notification n, Channels channels) throws IOException, InterruptedException {
        if (!channels.webhookEnabled()) {
            return false;
        }
        URI target = URI.create(channels.webhookUrl());
        if (!channels.trusted() && !allowPrivateWebhooks) {
            WebhookAddressPolicy.check(target);
        }
        var incident = new LinkedHashMap<String, Object>();
        incident.put("id", n.incidentId());
        incident.put("title", n.title());
        incident.put("service", n.serviceName());
        incident.put("rule", n.ruleName());
        incident.put("severity", n.severity());
        incident.put("status", n.status());
        incident.put("firstDetectedAt", n.firstDetectedAt().toString());
        incident.put("url", n.url());
        var payload = new LinkedHashMap<String, Object>();
        payload.put("text", n.text());
        payload.put("event", "incident." + n.kind().toLowerCase());
        payload.put("incident", incident);
        if (n.personal()) {
            payload.put("recipient", Map.of("name", n.recipientName(), "email", n.recipientEmail()));
            payload.put("escalationLevel", n.escalationLevel());
        }
        // Slack with interactivity configured: buttons to take the incident or resolve it from the channel.
        if (channels.slackInteractive()
                && target.getHost() != null
                && target.getHost().endsWith("slack.com")
                && !"RESOLVED".equals(n.kind())) {
            payload.put("blocks", SlackBlocks.incident(n, channels.organizationId()));
        }
        String body = json.writeValueAsString(payload);

        var request = HttpRequest.newBuilder(target)
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (channels.signed()) {
            request.header("X-IncidentRadar-Signature", "sha256=" + hmac(channels.webhookSecret(), body));
        }
        var response = http.send(request.build(), HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() / 100 != 2) {
            throw new IOException("webhook answered HTTP " + response.statusCode());
        }
        return true;
    }

    private boolean sendEmail(Notification n, Channels channels) {
        // Paging and escalation go to the person called; the other notifications to the organization's list.
        var recipients = n.personal() ? List.of(n.recipientEmail()) : channels.emails();
        JavaMailSender sender = mail.getIfAvailable();
        if (recipients.isEmpty() || sender == null || smtpHost.isBlank()) {
            return false;
        }
        var message = new SimpleMailMessage();
        message.setFrom(properties.emailFrom());
        message.setTo(recipients.toArray(String[]::new));
        message.setSubject(n.subject());
        message.setText(n.text() + "\n\nOuvrir l'incident : " + n.url() + "\n");
        sender.send(message);
        return true;
    }

    /** Lets the receiver check that the call comes from IncidentRadar and was not altered. */
    static String hmac(String secret, String body) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
