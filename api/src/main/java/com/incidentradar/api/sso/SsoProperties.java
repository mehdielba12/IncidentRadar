package com.incidentradar.api.sso;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * {@code incidentradar.sso.*}: OpenID Connect providers users may sign in with. A provider without a client id
 * is off; with none, the login page shows no SSO button.
 *
 * @param publicUrl where the UI is served (the callback and the redirect after sign-in are built from it, never
 *                  from request headers)
 */
@ConfigurationProperties("incidentradar.sso")
public record SsoProperties(String publicUrl, Map<String, Provider> providers) {

    public SsoProperties {
        publicUrl = publicUrl == null ? "http://localhost:3000" : publicUrl.replaceAll("/+$", "");
        providers = providers == null ? Map.of() : Map.copyOf(providers);
    }

    /**
     * @param name       shown on the login button
     * @param issuerUri  OpenID Connect issuer; its configuration is discovered on the first sign-in
     * @param trustEmail treat the provider's email as verified even without {@code email_verified}: only for an
     *                   identity provider your organization runs (Keycloak, Entra ID single tenant…)
     */
    public record Provider(String name, String issuerUri, String clientId, String clientSecret, boolean trustEmail) {

        public boolean enabled() {
            return StringUtils.hasText(clientId) && StringUtils.hasText(issuerUri);
        }
    }

    public String callbackUri() {
        return publicUrl + "/api/auth/oidc/callback/{registrationId}";
    }
}
