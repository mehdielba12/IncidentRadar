package com.incidentradar.api.slack;

import com.incidentradar.api.incident.IncidentCommandService;
import com.incidentradar.common.organization.OrganizationRepository;
import io.swagger.v3.oas.annotations.Operation;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Buttons of the incident messages posted to Slack ("Prendre en charge", "Résoudre"). Slack calls this endpoint
 * (the app's Interactivity Request URL) with the click. The click is trusted only if Slack signed the exact body
 * with the signing secret of the organization named in the button, recently (replays older than 5 minutes are
 * refused), and if the incident belongs to that organization.
 */
@RestController
public class SlackController {

    static final String PATH = "/api/integrations/slack/actions";
    static final Duration MAX_AGE = Duration.ofMinutes(5);
    static final String TAKE = "incidentradar_take";
    static final String RESOLVE = "incidentradar_resolve";
    private static final Logger log = LoggerFactory.getLogger(SlackController.class);

    private final OrganizationRepository organizations;
    private final IncidentCommandService commands;
    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public SlackController(
            OrganizationRepository organizations,
            IncidentCommandService commands,
            NamedParameterJdbcTemplate jdbc,
            JsonMapper json) {
        this(organizations, commands, jdbc, json, Clock.systemUTC());
    }

    SlackController(
            OrganizationRepository organizations,
            IncidentCommandService commands,
            NamedParameterJdbcTemplate jdbc,
            JsonMapper json,
            Clock clock) {
        this.organizations = organizations;
        this.commands = commands;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @Operation(
            summary = "Slack interactivity (signed by Slack)",
            security = {})
    @PostMapping(
            path = PATH,
            consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> action(
            @RequestAttribute(name = SlackRawBodyFilter.ATTRIBUTE, required = false) String body,
            @RequestHeader(name = "X-Slack-Request-Timestamp", required = false) String timestamp,
            @RequestHeader(name = "X-Slack-Signature", required = false) String signature) {
        if (body == null || timestamp == null || signature == null || !timestamp.matches("\\d{1,12}")) {
            throw forbidden();
        }
        long age = Math.abs(clock.instant().getEpochSecond() - Long.parseLong(timestamp));
        if (age > MAX_AGE.toSeconds()) {
            throw forbidden();
        }

        JsonNode payload = payload(body);
        JsonNode action = payload.path("actions").path(0);
        String actionId = action.path("action_id").asString("");
        if (!TAKE.equals(actionId) && !RESOLVE.equals(actionId)) {
            return Map.of(); // the "Ouvrir" link button, or anything else: nothing to do
        }
        String[] value = action.path("value").asString("").split(":");
        if (value.length != 2 || !value[0].matches("\\d{1,18}") || !value[1].matches("\\d{1,18}")) {
            throw forbidden();
        }
        long organizationId = Long.parseLong(value[0]);
        long incidentId = Long.parseLong(value[1]);

        // Only now is the organization known, hence the secret to check the signature with.
        String secret = organizations
                .findById(organizationId)
                .map(o -> o.getSlackSigningSecret())
                .orElse(null);
        if (secret == null || !validSignature(secret, timestamp, body, signature)) {
            throw forbidden();
        }
        boolean belongs = !jdbc.queryForList(
                        """
                        SELECT i.id FROM incidents i JOIN services s ON s.id = i.service_id
                        WHERE i.id = :id AND s.organization_id = :org
                        """, new MapSqlParameterSource("id", incidentId).addValue("org", organizationId), Long.class)
                .isEmpty();
        if (!belongs) {
            throw forbidden();
        }

        String user = payload.path("user")
                .path("username")
                .asString(payload.path("user").path("name").asString("Slack"));
        String status = commands.fromSlack(incidentId, RESOLVE.equals(actionId), user);
        log.info("Slack user {} set incident {} to {}", user, incidentId, status);
        String text = "RESOLVED".equals(status)
                ? "✅ Incident #" + incidentId + " résolu par @" + user
                : "👀 Incident #" + incidentId + " pris en charge par @" + user;
        // Posted in the thread of the message; the original stays, with its buttons, for the others.
        return Map.of("response_type", "in_channel", "replace_original", false, "text", text);
    }

    private JsonNode payload(String body) {
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals("payload")) {
                try {
                    return json.readTree(URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
                } catch (RuntimeException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed Slack payload");
                }
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing Slack payload");
    }

    /** Slack's scheme: {@code v0=} + HMAC-SHA256 of {@code v0:<timestamp>:<body>}, compared in constant time. */
    static boolean validSignature(String secret, String timestamp, String body, String signature) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "v0="
                    + HexFormat.of()
                            .formatHex(mac.doFinal(("v0:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid Slack request");
    }
}
