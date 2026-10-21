package com.incidentradar.api.sso;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.stereotype.Component;

/**
 * The enabled SSO providers, as Spring Security client registrations (authorization code flow with PKCE).
 *
 * <p>Google's endpoints are known; any other provider's are discovered from its issuer on first use, not at
 * startup, so an identity provider being down never keeps the API from starting.
 */
@Component
public class SsoRegistrations implements ClientRegistrationRepository {

    private static final Logger log = LoggerFactory.getLogger(SsoRegistrations.class);
    static final String GOOGLE_ISSUER = "https://accounts.google.com";

    /** A provider as the login page lists it. */
    public record ProviderInfo(String id, String name) {}

    private final SsoProperties properties;
    private final Map<String, ClientRegistration> resolved = new ConcurrentHashMap<>();

    public SsoRegistrations(SsoProperties properties) {
        this.properties = properties;
    }

    public List<ProviderInfo> providers() {
        return properties.providers().entrySet().stream()
                .filter(e -> e.getValue().enabled())
                .map(e -> new ProviderInfo(e.getKey(), e.getValue().name()))
                .sorted(Comparator.comparing(ProviderInfo::id))
                .toList();
    }

    public SsoProperties.Provider provider(String registrationId) {
        var provider = properties.providers().get(registrationId);
        return provider != null && provider.enabled() ? provider : null;
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        var provider = provider(registrationId);
        if (provider == null) {
            return null;
        }
        return resolved.computeIfAbsent(registrationId, id -> build(id, provider));
    }

    private ClientRegistration build(String id, SsoProperties.Provider provider) {
        ClientRegistration.Builder builder = GOOGLE_ISSUER.equals(provider.issuerUri())
                ? CommonOAuth2Provider.GOOGLE.getBuilder(id)
                : ClientRegistrations.fromIssuerLocation(provider.issuerUri()).registrationId(id);
        log.info("SSO provider {} ready ({})", id, provider.issuerUri());
        return builder.clientId(provider.clientId())
                .clientSecret(provider.clientSecret())
                .clientName(provider.name())
                .scope("openid", "profile", "email")
                .redirectUri(properties.callbackUri())
                .build();
    }
}
