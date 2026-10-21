package com.incidentradar.api.sso;

import com.incidentradar.common.incident.DefaultRules;
import com.incidentradar.common.organization.Organization;
import com.incidentradar.common.organization.OrganizationRepository;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.incidentradar.common.user.UserRepository;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Finds or creates the IncidentRadar account of a person signed in with an identity provider.
 *
 * <ol>
 *   <li>An identity already linked ({@code provider}, {@code subject}) signs in its user.
 *   <li>Otherwise the provider must vouch for the email ({@code email_verified}, or a provider marked as trusted):
 *       <ul>
 *         <li>an account with that email is linked and signed in. Its password stops working: someone who
 *             registered the address without owning it keeps no access to the account;
 *         <li>if an organization claimed the email's domain, the person joins it as a reader;
 *         <li>if sign-up is open, a new organization is created with the person as its administrator.
 *       </ul>
 * </ol>
 */
@Service
public class SsoAccountService {

    private static final Logger log = LoggerFactory.getLogger(SsoAccountService.class);

    /** Why a sign-in was refused; sent to the login page as {@code ?sso_error=}. */
    public enum Refusal {
        EMAIL_NOT_VERIFIED,
        ACCOUNT_DISABLED,
        NO_ACCOUNT,
        PROVIDER_ERROR
    }

    public static class RefusedException extends RuntimeException {
        private final Refusal refusal;

        RefusedException(Refusal refusal) {
            super(refusal.name());
            this.refusal = refusal;
        }

        public Refusal refusal() {
            return refusal;
        }
    }

    /** What the identity provider says about the person. */
    public record Identity(String provider, String subject, String email, boolean emailVerified, String fullName) {}

    private final UserRepository users;
    private final OrganizationRepository organizations;
    private final PasswordEncoder passwordEncoder;
    private final NamedParameterJdbcTemplate jdbc;
    private final boolean signupEnabled;
    private final SecureRandom random = new SecureRandom();

    public SsoAccountService(
            UserRepository users,
            OrganizationRepository organizations,
            PasswordEncoder passwordEncoder,
            NamedParameterJdbcTemplate jdbc,
            @Value("${incidentradar.signup.enabled:true}") boolean signupEnabled) {
        this.users = users;
        this.organizations = organizations;
        this.passwordEncoder = passwordEncoder;
        this.jdbc = jdbc;
        this.signupEnabled = signupEnabled;
    }

    @Transactional
    public User signIn(Identity identity) {
        var linked = jdbc.queryForList(
                "SELECT user_id FROM user_identities WHERE provider = :provider AND subject = :subject",
                new MapSqlParameterSource("provider", identity.provider()).addValue("subject", identity.subject()),
                Long.class);
        if (!linked.isEmpty()) {
            return active(users.findById(linked.getFirst()).orElseThrow());
        }

        if (!identity.emailVerified() || !StringUtils.hasText(identity.email())) {
            throw new RefusedException(Refusal.EMAIL_NOT_VERIFIED);
        }
        String email = identity.email().toLowerCase(Locale.ROOT);
        var existing = users.findByEmail(email);
        if (existing.isPresent()) {
            var user = active(existing.get());
            user.setPasswordHash(unusablePassword());
            user.revokeTokens();
            link(user, identity);
            log.info("SSO {} linked to existing account {}", identity.provider(), user.getId());
            return user;
        }

        String domain = email.substring(email.indexOf('@') + 1);
        var claimed = organizations.findBySsoDomain(domain);
        if (claimed.isPresent()) {
            var user = create(claimed.get().getId(), email, identity, Role.VIEWER);
            log.info(
                    "SSO {}: new reader {} joined organization {}",
                    identity.provider(),
                    user.getId(),
                    claimed.get().getId());
            return user;
        }
        if (!signupEnabled) {
            throw new RefusedException(Refusal.NO_ACCOUNT);
        }
        var organization = organizations.save(new Organization(defaultOrganizationName(identity, domain)));
        jdbc.update(DefaultRules.INSERT_SQL, new MapSqlParameterSource("organizationId", organization.getId()));
        var user = create(organization.getId(), email, identity, Role.ADMIN);
        log.info("SSO {}: organization {} created by {}", identity.provider(), organization.getId(), user.getId());
        return user;
    }

    /** Whether the user signed in with SSO with this email domain at least once: needed to claim the domain. */
    @Transactional(readOnly = true)
    public boolean provedDomain(long userId, String domain) {
        var user = users.findById(userId).orElseThrow();
        boolean ssoLinked = !jdbc.queryForList(
                        "SELECT id FROM user_identities WHERE user_id = :id",
                        new MapSqlParameterSource("id", userId),
                        Long.class)
                .isEmpty();
        return ssoLinked && user.getEmail().endsWith("@" + domain);
    }

    private User create(long organizationId, String email, Identity identity, Role role) {
        String name = StringUtils.hasText(identity.fullName())
                ? identity.fullName().strip()
                : email.substring(0, email.indexOf('@'));
        var user = users.saveAndFlush(new User(
                organizationId, email, name.length() > 120 ? name.substring(0, 120) : name, unusablePassword(), role));
        link(user, identity);
        return user;
    }

    private void link(User user, Identity identity) {
        jdbc.update(
                "INSERT INTO user_identities (user_id, provider, subject) VALUES (:user, :provider, :subject)",
                new MapSqlParameterSource("user", user.getId())
                        .addValue("provider", identity.provider())
                        .addValue("subject", identity.subject()));
    }

    private static User active(User user) {
        if (!user.isActive()) {
            throw new RefusedException(Refusal.ACCOUNT_DISABLED);
        }
        return user;
    }

    /** A hash of a random secret nobody knows: the account signs in with SSO only. */
    private String unusablePassword() {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return passwordEncoder.encode(Base64.getEncoder().encodeToString(secret));
    }

    private static String defaultOrganizationName(Identity identity, String domain) {
        String base = PublicEmailDomains.contains(domain)
                ? (StringUtils.hasText(identity.fullName())
                        ? identity.fullName().strip()
                        : domain)
                : domain;
        String name = "Équipe " + base;
        return name.length() > 100 ? name.substring(0, 100) : name;
    }
}
