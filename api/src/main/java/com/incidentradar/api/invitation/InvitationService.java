package com.incidentradar.api.invitation;

import com.incidentradar.common.organization.OrganizationRepository;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.incidentradar.common.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Invitations: an administrator invites a colleague by email; the link lets them choose their name and password and
 * joins them to the organization with the chosen role. The link's secret is shown once (and emailed when SMTP is
 * configured); only its SHA-256 hash is stored. A link works once, for 7 days, unless revoked.
 */
@Service
public class InvitationService {

    static final Duration VALIDITY = Duration.ofDays(7);
    private static final Logger log = LoggerFactory.getLogger(InvitationService.class);

    public record Invitation(
            long id, String email, Role role, Instant createdAt, Instant expiresAt, String invitedBy, String status) {}

    /** The invitation just created: its link is returned this once. */
    public record Created(Invitation invitation, String link, boolean emailed) {}

    /** What the person opening the link sees before accepting. */
    public record Preview(String organizationName, String email, Role role, Instant expiresAt) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final UserRepository users;
    private final OrganizationRepository organizations;
    private final PasswordEncoder passwordEncoder;
    private final ObjectProvider<JavaMailSender> mail;
    private final String smtpHost;
    private final String mailFrom;
    private final String publicUrl;
    private final SecureRandom random = new SecureRandom();

    public InvitationService(
            NamedParameterJdbcTemplate jdbc,
            UserRepository users,
            OrganizationRepository organizations,
            PasswordEncoder passwordEncoder,
            ObjectProvider<JavaMailSender> mail,
            @Value("${spring.mail.host:}") String smtpHost,
            @Value("${incidentradar.mail.from:incidentradar@localhost}") String mailFrom,
            @Value("${incidentradar.sso.public-url:http://localhost:3000}") String publicUrl) {
        this.jdbc = jdbc;
        this.users = users;
        this.organizations = organizations;
        this.passwordEncoder = passwordEncoder;
        this.mail = mail;
        this.smtpHost = smtpHost;
        this.mailFrom = mailFrom;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
    }

    @Transactional
    public Created invite(long organizationId, long adminId, String rawEmail, Role role) {
        String email = rawEmail.strip().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account already exists with this email");
        }
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant expires = Instant.now().plus(VALIDITY);
        long id = jdbc.queryForObject(
                """
                INSERT INTO invitations (organization_id, email, role, token_hash, invited_by, expires_at)
                VALUES (:org, :email, :role, :hash, :admin, :expires) RETURNING id
                """,
                new MapSqlParameterSource()
                        .addValue("org", organizationId)
                        .addValue("email", email)
                        .addValue("role", role.name())
                        .addValue("hash", hash(token))
                        .addValue("admin", adminId)
                        .addValue("expires", Timestamp.from(expires)),
                Long.class);
        String link = publicUrl + "/invite/" + token;
        boolean emailed = sendEmail(organizationId, email, link);
        return new Created(find(organizationId, id), link, emailed);
    }

    @Transactional(readOnly = true)
    public List<Invitation> list(long organizationId) {
        return jdbc.query(
                SELECT + " WHERE i.organization_id = :org ORDER BY i.created_at DESC LIMIT 100",
                new MapSqlParameterSource("org", organizationId),
                (rs, n) -> map(rs));
    }

    @Transactional
    public void revoke(long organizationId, long id) {
        int updated = jdbc.update("""
                UPDATE invitations SET revoked_at = now()
                WHERE id = :id AND organization_id = :org AND accepted_at IS NULL AND revoked_at IS NULL
                """, new MapSqlParameterSource("id", id).addValue("org", organizationId));
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No pending invitation with this id");
        }
    }

    @Transactional(readOnly = true)
    public Preview preview(String token) {
        return jdbc
                .query(
                        """
                        SELECT o.name, i.email, i.role, i.expires_at FROM invitations i
                        JOIN organizations o ON o.id = i.organization_id
                        WHERE i.token_hash = :hash AND i.accepted_at IS NULL AND i.revoked_at IS NULL
                          AND i.expires_at > now()
                        """,
                        new MapSqlParameterSource("hash", hash(token)),
                        (rs, n) -> new Preview(
                                rs.getString(1),
                                rs.getString(2),
                                Role.valueOf(rs.getString(3)),
                                rs.getTimestamp(4).toInstant()))
                .stream()
                .findFirst()
                .orElseThrow(InvitationService::invalid);
    }

    /** Creates the account; the invitation row is locked so a link used twice at once creates one account. */
    @Transactional
    public User accept(String token, String fullName, String password) {
        var rows = jdbc.queryForList("""
                SELECT id, organization_id, email, role FROM invitations
                WHERE token_hash = :hash AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at > now()
                FOR UPDATE
                """, new MapSqlParameterSource("hash", hash(token)));
        if (rows.isEmpty()) {
            throw invalid();
        }
        var row = rows.getFirst();
        String email = (String) row.get("email");
        if (users.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account already exists with this email");
        }
        User user;
        try {
            user = users.saveAndFlush(new User(
                    ((Number) row.get("organization_id")).longValue(),
                    email,
                    fullName.strip(),
                    passwordEncoder.encode(password),
                    Role.valueOf((String) row.get("role"))));
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account already exists with this email");
        }
        jdbc.update(
                "UPDATE invitations SET accepted_at = now() WHERE id = :id",
                new MapSqlParameterSource("id", row.get("id")));
        return user;
    }

    private static final String SELECT = """
            SELECT i.id, i.email, i.role, i.created_at, i.expires_at, u.full_name AS invited_by,
                   CASE WHEN i.accepted_at IS NOT NULL THEN 'ACCEPTED'
                        WHEN i.revoked_at IS NOT NULL THEN 'REVOKED'
                        WHEN i.expires_at <= now() THEN 'EXPIRED'
                        ELSE 'PENDING' END AS status
            FROM invitations i JOIN users u ON u.id = i.invited_by
            """;

    private Invitation find(long organizationId, long id) {
        return jdbc.queryForObject(
                SELECT + " WHERE i.id = :id AND i.organization_id = :org",
                new MapSqlParameterSource("id", id).addValue("org", organizationId),
                (rs, n) -> map(rs));
    }

    private static Invitation map(ResultSet rs) throws SQLException {
        return new Invitation(
                rs.getLong("id"),
                rs.getString("email"),
                Role.valueOf(rs.getString("role")),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getString("invited_by"),
                rs.getString("status"));
    }

    /** Best effort: without SMTP, or if sending fails, the administrator still has the link to share. */
    private boolean sendEmail(long organizationId, String email, String link) {
        JavaMailSender sender = mail.getIfAvailable();
        if (!StringUtils.hasText(smtpHost) || sender == null) {
            return false;
        }
        String organization =
                organizations.findById(organizationId).orElseThrow().getName();
        var message = new SimpleMailMessage();
        message.setFrom(mailFrom);
        message.setTo(email);
        message.setSubject("Invitation : " + organization + " sur IncidentRadar");
        message.setText("""
                Vous êtes invité(e) à rejoindre %s sur IncidentRadar.
                You are invited to join %s on IncidentRadar.

                %s

                Ce lien est valable 7 jours / This link is valid for 7 days.
                """.formatted(organization, organization, link));
        try {
            sender.send(message);
            return true;
        } catch (MailException e) {
            log.warn("Invitation email to {} could not be sent: {}", email, e.getMessage());
            return false;
        }
    }

    static String hash(String token) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.GONE, "This invitation is invalid, used or expired");
    }
}
