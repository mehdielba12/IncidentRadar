package com.incidentradar.api.demo;

import com.incidentradar.api.user.CreateUserRequest;
import com.incidentradar.api.user.UserService;
import com.incidentradar.common.organization.Organization;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.UserRepository;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the public demo usable: creates the read-only visitor account, and resolves the incidents of the
 * demo services once their failure has been over for a while, so every visitor starts from a clean demo.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty("incidentradar.demo.enabled")
public class DemoMaintenance implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoMaintenance.class);

    private final DemoProperties properties;
    private final UserRepository users;
    private final UserService userService;
    private final NamedParameterJdbcTemplate jdbc;

    public DemoMaintenance(
            DemoProperties properties, UserRepository users, UserService userService, NamedParameterJdbcTemplate jdbc) {
        this.properties = properties;
        this.users = users;
        this.userService = userService;
        this.jdbc = jdbc;
    }

    /** The visitor account has a random password nobody knows: visitors get in through the demo session. */
    @Override
    public void run(ApplicationArguments args) {
        if (users.findByEmail(properties.visitorEmail()).isPresent()) {
            return;
        }
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        userService.create(
                Organization.DEFAULT_ID,
                new CreateUserRequest(
                        properties.visitorEmail(),
                        "Visiteur de la démo",
                        Role.VIEWER,
                        Base64.getUrlEncoder().encodeToString(secret)));
        log.info("Created the demo visitor account {}", properties.visitorEmail());
    }

    /**
     * Resolves, as the platform (no author), the open incidents of the demo services whose condition has
     * been over for {@code autoResolveAfter}. Rows locked by a user acting on them are skipped, and the
     * status check in the update keeps two API instances from resolving the same incident twice.
     */
    @Scheduled(fixedDelayString = "60s", initialDelayString = "60s")
    @Transactional
    public void resolveFinishedIncidents() {
        var params = new MapSqlParameterSource()
                .addValue("services", properties.services())
                .addValue("organizationId", Organization.DEFAULT_ID)
                .addValue("before", Timestamp.from(Instant.now().minus(properties.autoResolveAfter())));
        var resolved = jdbc.query("""
                WITH done AS (
                    SELECT i.id, i.status FROM incidents i JOIN services s ON s.id = i.service_id
                    WHERE i.status <> 'RESOLVED' AND NOT i.condition_active AND i.last_detected_at < :before
                      AND s.name IN (:services) AND s.organization_id = :organizationId
                    FOR UPDATE OF i SKIP LOCKED
                )
                UPDATE incidents i SET status = 'RESOLVED', resolved_at = now()
                FROM done WHERE i.id = done.id AND i.status <> 'RESOLVED'
                RETURNING i.id, done.status AS previous
                """, params, (rs, n) -> new Object[] {rs.getLong("id"), rs.getString("previous")});
        for (Object[] incident : resolved) {
            var event = new MapSqlParameterSource().addValue("id", incident[0]).addValue("from", incident[1]);
            jdbc.update("""
                    INSERT INTO incident_events (incident_id, type, author_id, payload)
                    VALUES (:id, 'STATUS_CHANGED', NULL,
                            json_build_object('from', CAST(:from AS TEXT), 'to', 'RESOLVED', 'automatic', TRUE))
                    """, event);
            jdbc.update("""
                    INSERT INTO incident_events (incident_id, type, author_id, payload)
                    VALUES (:id, 'COMMENTED', NULL,
                            json_build_object('text', 'Résolu automatiquement : mode démo, panne terminée.'))
                    """, event);
            jdbc.update("INSERT INTO notification_outbox (incident_id, kind) VALUES (:id, 'RESOLVED')", event);
        }
        if (!resolved.isEmpty()) {
            log.info("Demo: resolved {} finished incident(s)", resolved.size());
        }
    }
}
