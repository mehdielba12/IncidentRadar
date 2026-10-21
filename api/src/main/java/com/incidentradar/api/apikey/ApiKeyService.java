package com.incidentradar.api.apikey;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.common.user.Role;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * API keys: {@code irk_<prefix>_<secret>}. The prefix finds the key, the secret is checked against its SHA-256 hash in
 * constant time. A key authenticates as the administrator who created it, with the rights of its scope (READ: viewer,
 * WRITE: developer), as long as that administrator is still active.
 */
@Service
public class ApiKeyService {

    static final String PREFIX = "irk_";
    private static final SecureRandom RANDOM = new SecureRandom();

    public record ApiKey(
            long id,
            String name,
            String prefix,
            String scope,
            String createdBy,
            Instant createdAt,
            Instant expiresAt,
            Instant lastUsedAt,
            Instant revokedAt) {}

    public record Created(ApiKey apiKey, String key) {}

    /** Who a request authenticated with a key is. */
    public record KeyPrincipal(long keyId, String keyName, AuthenticatedUser user) {}

    private final NamedParameterJdbcTemplate jdbc;

    public ApiKeyService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ApiKey> list(long organizationId) {
        return jdbc.query(
                SELECT + " WHERE k.organization_id = :org ORDER BY k.revoked_at IS NOT NULL, k.created_at DESC",
                new MapSqlParameterSource("org", organizationId),
                (rs, n) -> new ApiKey(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("prefix"),
                        rs.getString("scope"),
                        rs.getString("creator_name"),
                        rs.getTimestamp("created_at").toInstant(),
                        instant(rs.getTimestamp("expires_at")),
                        instant(rs.getTimestamp("last_used_at")),
                        instant(rs.getTimestamp("revoked_at"))));
    }

    @Transactional
    public Created create(AuthenticatedUser admin, String name, String scope, Integer expiresInDays) {
        String prefix = token(6);
        String secret = token(24);
        Instant expires = expiresInDays == null ? null : Instant.now().plus(Duration.ofDays(expiresInDays));
        long id = jdbc.queryForObject(
                """
                INSERT INTO api_keys (organization_id, name, prefix, key_hash, scope, created_by, expires_at)
                VALUES (:org, :name, :prefix, :hash, :scope, :user, :expires) RETURNING id
                """,
                new MapSqlParameterSource("org", admin.organizationId())
                        .addValue("name", name.strip())
                        .addValue("prefix", prefix)
                        .addValue("hash", sha256(secret))
                        .addValue("scope", scope)
                        .addValue("user", admin.id())
                        .addValue("expires", expires == null ? null : Timestamp.from(expires)),
                Long.class);
        var created = list(admin.organizationId()).stream()
                .filter(k -> k.id() == id)
                .findFirst()
                .orElseThrow();
        return new Created(created, PREFIX + prefix + "_" + secret);
    }

    @Transactional
    public void revoke(long organizationId, long id) {
        int updated = jdbc.update(
                "UPDATE api_keys SET revoked_at = now() WHERE id = :id AND organization_id = :org AND revoked_at IS NULL",
                new MapSqlParameterSource("id", id).addValue("org", organizationId));
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "API key not found");
        }
    }

    /** The principal of a valid key, else empty (unknown, wrong secret, revoked, expired, creator inactive). */
    public Optional<KeyPrincipal> authenticate(String raw) {
        if (raw == null || !raw.startsWith(PREFIX)) {
            return Optional.empty();
        }
        String rest = raw.substring(PREFIX.length());
        int separator = rest.indexOf('_');
        if (separator <= 0) {
            return Optional.empty();
        }
        String prefix = rest.substring(0, separator);
        String secret = rest.substring(separator + 1);
        var rows = jdbc.queryForList("""
                SELECT k.id, k.name, k.key_hash, k.scope, u.id AS user_id, u.organization_id, u.email, u.role
                FROM api_keys k JOIN users u ON u.id = k.created_by
                WHERE k.prefix = :prefix AND k.revoked_at IS NULL AND (k.expires_at IS NULL OR k.expires_at > now())
                  AND u.active AND u.organization_id = k.organization_id
                """, new MapSqlParameterSource("prefix", prefix));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var row = rows.getFirst();
        if (!MessageDigest.isEqual(
                sha256(secret).getBytes(StandardCharsets.UTF_8),
                ((String) row.get("key_hash")).getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        long keyId = ((Number) row.get("id")).longValue();
        // Last use, at most once a minute (no write per request).
        jdbc.update(
                "UPDATE api_keys SET last_used_at = now() WHERE id = :id AND (last_used_at IS NULL OR last_used_at < now() - interval '1 minute')",
                new MapSqlParameterSource("id", keyId));
        Role creator = Role.valueOf((String) row.get("role"));
        Role scoped = "WRITE".equals(row.get("scope")) ? Role.DEVELOPER : Role.VIEWER;
        // Never more than the creator has (a creator demoted to viewer keeps WRITE keys at viewer).
        Role role = creator == Role.VIEWER ? Role.VIEWER : scoped;
        return Optional.of(new KeyPrincipal(
                keyId,
                (String) row.get("name"),
                new AuthenticatedUser(
                        ((Number) row.get("user_id")).longValue(),
                        ((Number) row.get("organization_id")).longValue(),
                        (String) row.get("email"),
                        role)));
    }

    private static final String SELECT = """
            SELECT k.*, u.full_name AS creator_name FROM api_keys k JOIN users u ON u.id = k.created_by
            """;

    private static String token(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(b)
                .replace('_', 'x')
                .replace('-', 'y');
    }

    static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
