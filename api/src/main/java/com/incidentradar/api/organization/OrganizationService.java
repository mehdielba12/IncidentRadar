package com.incidentradar.api.organization;

import com.incidentradar.api.organization.OrganizationDtos.NotificationSettings;
import com.incidentradar.api.organization.OrganizationDtos.NotificationSettingsRequest;
import com.incidentradar.api.organization.OrganizationDtos.OrganizationResponse;
import com.incidentradar.api.sso.PublicEmailDomains;
import com.incidentradar.api.sso.SsoAccountService;
import com.incidentradar.common.incident.DefaultRules;
import com.incidentradar.common.organization.Organization;
import com.incidentradar.common.organization.OrganizationRepository;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.incidentradar.common.user.UserRepository;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrganizationService {

    private final OrganizationRepository organizations;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final NamedParameterJdbcTemplate jdbc;
    private final SsoAccountService ssoAccounts;

    public OrganizationService(
            OrganizationRepository organizations,
            UserRepository users,
            PasswordEncoder passwordEncoder,
            NamedParameterJdbcTemplate jdbc,
            SsoAccountService ssoAccounts) {
        this.organizations = organizations;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jdbc = jdbc;
        this.ssoAccounts = ssoAccounts;
    }

    /** Creates an organization with the default alert rules, and its first administrator. */
    @Transactional
    public User signUp(SignupRequest request) {
        String email = request.email().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(email)) {
            throw emailInUse();
        }
        var organization =
                organizations.save(new Organization(request.organizationName().strip()));
        jdbc.update(DefaultRules.INSERT_SQL, new MapSqlParameterSource("organizationId", organization.getId()));
        try {
            return users.saveAndFlush(new User(
                    organization.getId(),
                    email,
                    request.fullName().strip(),
                    passwordEncoder.encode(request.password()),
                    Role.ADMIN));
        } catch (DataIntegrityViolationException e) {
            // Concurrent sign-up with the same email: the unique index decides, and the organization is rolled back.
            throw emailInUse();
        }
    }

    @Transactional(readOnly = true)
    public OrganizationResponse get(long organizationId) {
        return OrganizationResponse.from(find(organizationId));
    }

    @Transactional
    public OrganizationResponse rename(long organizationId, String name) {
        var organization = find(organizationId);
        organization.setName(name.strip());
        return OrganizationResponse.from(organization);
    }

    /**
     * Claims an email domain for SSO. Only an administrator who signed in with SSO with an address of that domain
     * may: the identity provider vouched that they own it. Public mailbox domains cannot be claimed.
     */
    @Transactional
    public OrganizationResponse claimSsoDomain(long organizationId, long adminId, String requested) {
        var organization = find(organizationId);
        String domain = StringUtils.hasText(requested) ? requested.strip().toLowerCase(Locale.ROOT) : null;
        if (domain != null) {
            if (PublicEmailDomains.contains(domain)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A public email domain cannot be claimed");
            }
            if (!ssoAccounts.provedDomain(adminId, domain)) {
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN, "Sign in with SSO using an address of this domain to claim it");
            }
            var owner = organizations.findBySsoDomain(domain);
            if (owner.isPresent() && !owner.get().getId().equals(organizationId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Another organization claimed this domain");
            }
        }
        organization.setSsoDomain(domain);
        try {
            organizations.flush();
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Another organization claimed this domain");
        }
        return OrganizationResponse.from(organization);
    }

    /** Turns the public status page on or off; the address must be free. */
    @Transactional
    public OrganizationResponse statusPage(long organizationId, boolean enabled, String requestedSlug) {
        var organization = find(organizationId);
        String slug = StringUtils.hasText(requestedSlug) ? requestedSlug.strip() : null;
        if (enabled && slug == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The status page needs an address");
        }
        if (slug != null) {
            var owner = organizations.findByStatusPageSlug(slug);
            if (owner.isPresent() && !owner.get().getId().equals(organizationId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This address is taken");
            }
        }
        organization.setStatusPage(enabled, slug);
        try {
            organizations.flush();
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This address is taken");
        }
        return OrganizationResponse.from(organization);
    }

    @Transactional(readOnly = true)
    public NotificationSettings notifications(long organizationId) {
        return settings(find(organizationId));
    }

    @Transactional
    public NotificationSettings updateNotifications(long organizationId, NotificationSettingsRequest request) {
        var organization = find(organizationId);
        String url =
                StringUtils.hasText(request.webhookUrl()) ? request.webhookUrl().strip() : null;
        String secret = request.webhookSecret() == null
                ? organization.getWebhookSecret()
                : StringUtils.hasText(request.webhookSecret()) ? request.webhookSecret() : null;
        List<String> emails = request.emails() == null
                ? List.of()
                : request.emails().stream()
                        .map(e -> e.strip().toLowerCase(Locale.ROOT))
                        .distinct()
                        .toList();
        organization.setNotifications(url, secret, emails.isEmpty() ? null : String.join(",", emails));
        if (request.slackSigningSecret() != null) {
            organization.setSlackSigningSecret(
                    StringUtils.hasText(request.slackSigningSecret())
                            ? request.slackSigningSecret().strip()
                            : null);
        }
        return settings(organization);
    }

    private static NotificationSettings settings(Organization organization) {
        List<String> emails = organization.getNotifyEmails() == null
                ? List.of()
                : Arrays.stream(organization.getNotifyEmails().split(","))
                        .filter(StringUtils::hasText)
                        .toList();
        return new NotificationSettings(
                organization.getWebhookUrl(),
                StringUtils.hasText(organization.getWebhookSecret()),
                emails,
                StringUtils.hasText(organization.getSlackSigningSecret()));
    }

    private Organization find(long id) {
        return organizations
                .findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organization not found"));
    }

    private static ResponseStatusException emailInUse() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Email already in use");
    }
}
