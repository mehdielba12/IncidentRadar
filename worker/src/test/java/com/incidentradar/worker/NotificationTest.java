package com.incidentradar.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import com.incidentradar.worker.notification.NotificationSender;
import com.incidentradar.worker.rules.RuleEvaluationJob;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Outbox delivery to a webhook (local HTTP server) and by email (GreenMail SMTP server). */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "incidentradar.notifications.webhook-secret=shh",
            "incidentradar.notifications.email-to=oncall@example.com",
            "spring.mail.host=127.0.0.1",
            "spring.mail.port=3025",
            "incidentradar.public-url=https://radar.example.com/"
        })
@ActiveProfiles("test")
@Import(NotificationTest.Postgres.class)
class NotificationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Postgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17-alpine");
        }
    }

    @RegisterExtension
    static final GreenMailExtension MAIL = new GreenMailExtension(ServerSetupTest.SMTP)
            .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication());

    // Fake webhook receiver: answers with the status in `webhookStatus`, records requests.
    private static final List<String> BODIES = new CopyOnWriteArrayList<>();
    private static final List<String> SIGNATURES = new CopyOnWriteArrayList<>();
    private static final AtomicInteger WEBHOOK_STATUS = new AtomicInteger(200);
    private static final HttpServer WEBHOOK = startWebhook();

    private static HttpServer startWebhook() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/hook", exchange -> {
                BODIES.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                SIGNATURES.add(exchange.getRequestHeaders().getFirst("X-IncidentRadar-Signature"));
                exchange.sendResponseHeaders(WEBHOOK_STATUS.get(), -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void webhookUrl(DynamicPropertyRegistry registry) {
        registry.add(
                "incidentradar.notifications.webhook-url",
                () -> "http://127.0.0.1:" + WEBHOOK.getAddress().getPort() + "/hook");
    }

    @AfterAll
    static void stopWebhook() {
        WEBHOOK.stop(0);
    }

    @Autowired
    private RuleEvaluationJob rules;

    @Autowired
    private NotificationSender sender;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void openAnIncident() {
        jdbc.execute("TRUNCATE notification_outbox, incident_events, incidents, request_metrics, heartbeats,"
                + " services RESTART IDENTITY CASCADE");
        BODIES.clear();
        SIGNATURES.clear();
        WEBHOOK_STATUS.set(200);
        long service = jdbc.queryForObject(
                "INSERT INTO services (organization_id, name, environment) VALUES (1, 'catalogue', 'PRODUCTION') RETURNING id",
                Long.class);
        var rows = new ArrayList<Object[]>();
        Instant now = Instant.now();
        for (int i = 0; i < 50; i++) {
            rows.add(new Object[] {service, UUID.randomUUID(), Timestamp.from(now.minusSeconds(10)), i < 20 ? 500 : 200
            });
        }
        jdbc.batchUpdate(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms)"
                        + " VALUES (?, ?, ?, '/api/products', ?, 30)",
                rows);
        rules.evaluateAll(now); // opens "Erreurs élevées" and queues the notification
    }

    @Test
    void aPageGoesByEmailToThePersonCalledAndToTheWebhook() throws Exception {
        sender.deliverPending(); // the "opened" notification
        MAIL.purgeEmailFromAllMailboxes();
        BODIES.clear();
        long incident = jdbc.queryForObject("SELECT id FROM incidents", Long.class);
        jdbc.update(
                "INSERT INTO notification_outbox (incident_id, kind, recipient_email, recipient_name, escalation_level)"
                        + " VALUES (?, 'PAGED', 'nadia@example.com', 'Nadia', 1)",
                incident);

        assertThat(sender.deliverPending()).isEqualTo(1);

        var messages = MAIL.getReceivedMessages();
        assertThat(messages).hasSize(1);
        assertThat(messages[0].getAllRecipients()).extracting(Object::toString).containsExactly("nadia@example.com");
        assertThat(messages[0].getSubject()).contains("Astreinte : Nadia");
        assertThat(BODIES.getFirst())
                .contains("\"event\":\"incident.paged\"", "nadia@example.com", "\"escalationLevel\":1");
    }

    @Test
    void anOpenedIncidentIsQueuedThenDeliveredByWebhookAndEmail() {
        assertThat(jdbc.queryForList("SELECT kind FROM notification_outbox", String.class))
                .containsExactly("OPENED");

        assertThat(sender.deliverPending()).isEqualTo(1);

        assertThat(BODIES).hasSize(1);
        assertThat(BODIES.getFirst())
                .contains(
                        "\"event\":\"incident.opened\"",
                        "\"service\":\"catalogue\"",
                        "https://radar.example.com/incidents/1",
                        "Taux d'erreurs 5xx élevé sur catalogue");
        assertThat(SIGNATURES.getFirst()).isEqualTo("sha256=" + hmac("shh", BODIES.getFirst()));

        var mails = MAIL.getReceivedMessages();
        assertThat(mails).hasSize(1);
        assertThat(subject(mails[0])).startsWith("[IncidentRadar] Incident ouvert #1");
        assertThat(jdbc.queryForObject("SELECT sent_at IS NOT NULL FROM notification_outbox", Boolean.class))
                .isTrue();
        assertThat(sender.deliverPending()).isZero(); // never sent twice
    }

    @Test
    void withoutAnSmtpHostEmailIsOffInsteadOfRetried() {
        // SMTP_HOST= (empty) still makes Spring create a mail sender, pointing at localhost.
        ReflectionTestUtils.setField(sender, "smtpHost", "");
        try {
            sender.deliverPending();
        } finally {
            ReflectionTestUtils.setField(sender, "smtpHost", "127.0.0.1");
        }
        assertThat(MAIL.getReceivedMessages()).isEmpty();
        assertThat(BODIES).hasSize(1); // the webhook still gets it
        var row = jdbc.queryForMap("SELECT attempts, sent_at, last_error FROM notification_outbox");
        assertThat(row.get("sent_at")).isNotNull();
        assertThat(row.get("last_error")).isNull();
    }

    @Test
    void aFailedDeliveryIsRetriedLaterWithTheErrorKept() {
        WEBHOOK_STATUS.set(503);

        sender.deliverPending();

        var row = jdbc.queryForMap("SELECT attempts, sent_at, last_error, next_attempt_at FROM notification_outbox");
        assertThat(row.get("attempts")).isEqualTo(1);
        assertThat(row.get("sent_at")).isNull();
        assertThat((String) row.get("last_error")).contains("HTTP 503");
        assertThat(((Timestamp) row.get("next_attempt_at")).toInstant())
                .isAfter(Instant.now().plusSeconds(20));
        assertThat(sender.deliverPending()).isZero(); // not due yet

        WEBHOOK_STATUS.set(200);
        jdbc.update("UPDATE notification_outbox SET next_attempt_at = now()");
        assertThat(sender.deliverPending()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT attempts FROM notification_outbox", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void aBrokenWebhookNeitherBlocksTheEmailNorRepeatsIt() {
        WEBHOOK_STATUS.set(503);

        sender.deliverPending();

        assertThat(MAIL.getReceivedMessages()).hasSize(1); // the person on call is reached anyway
        assertThat(jdbc.queryForObject("SELECT sent_at IS NULL FROM notification_outbox", Boolean.class))
                .isTrue();

        WEBHOOK_STATUS.set(200);
        jdbc.update("UPDATE notification_outbox SET next_attempt_at = now()");
        sender.deliverPending();

        assertThat(MAIL.getReceivedMessages()).hasSize(1); // only the webhook was retried
        assertThat(BODIES).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT sent_at IS NOT NULL FROM notification_outbox", Boolean.class))
                .isTrue();
    }

    private static String subject(jakarta.mail.internet.MimeMessage message) {
        try {
            return message.getSubject();
        } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmac(String secret, String body) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
