package com.incidentradar.api.sso;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.SecurityFilterChain;

/**
 * SSO endpoints, apart from the stateless API chain:
 *
 * <ul>
 *   <li>{@code GET /api/auth/oidc/authorize/{provider}} redirects to the identity provider (authorization code
 *       flow, PKCE, state and nonce kept in an encrypted cookie);
 *   <li>{@code GET /api/auth/oidc/callback/{provider}} receives its answer, then {@link SsoLoginHandler} opens
 *       the IncidentRadar session.
 * </ul>
 */
@Configuration
@EnableConfigurationProperties(SsoProperties.class)
public class SsoSecurityConfig {

    static final String AUTHORIZE = "/api/auth/oidc/authorize";
    static final String CALLBACK = "/api/auth/oidc/callback/*";
    private static final Logger log = LoggerFactory.getLogger(SsoSecurityConfig.class);

    @Bean
    @Order(0)
    SecurityFilterChain ssoFilterChain(
            HttpSecurity http,
            SsoRegistrations registrations,
            CookieAuthorizationRequestRepository requests,
            SsoLoginHandler handler)
            throws Exception {
        return http.securityMatcher("/api/auth/oidc/**")
                .csrf(AbstractHttpConfigurer::disable) // state + PKCE protect the callback
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .oauth2Login(login -> login.clientRegistrationRepository(registrations)
                        .authorizedClientRepository(new NoStoredClients())
                        .authorizationEndpoint(a -> a.authorizationRequestResolver(resolver(registrations))
                                .authorizationRequestRepository(requests))
                        .redirectionEndpoint(r -> r.baseUri(CALLBACK))
                        .successHandler(handler)
                        .failureHandler(handler))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }

    /** PKCE on every request; an unknown or disabled provider, or one that cannot be reached, answers 404. */
    private static OAuth2AuthorizationRequestResolver resolver(SsoRegistrations registrations) {
        var delegate = new DefaultOAuth2AuthorizationRequestResolver(registrations, AUTHORIZE);
        delegate.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return new OAuth2AuthorizationRequestResolver() {
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return safely(() -> delegate.resolve(request));
            }

            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
                return safely(() -> delegate.resolve(request, registrationId));
            }
        };
    }

    private static OAuth2AuthorizationRequest safely(Supplier<OAuth2AuthorizationRequest> resolve) {
        try {
            return resolve.get();
        } catch (RuntimeException e) {
            log.warn("SSO provider unavailable: {}", e.getMessage());
            return null;
        }
    }

    /** The provider's tokens are not needed after sign-in: nothing is kept. */
    private static final class NoStoredClients implements OAuth2AuthorizedClientRepository {
        @Override
        public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
                String clientRegistrationId, Authentication principal, HttpServletRequest request) {
            return null;
        }

        @Override
        public void saveAuthorizedClient(
                OAuth2AuthorizedClient authorizedClient,
                Authentication principal,
                HttpServletRequest request,
                HttpServletResponse response) {}

        @Override
        public void removeAuthorizedClient(
                String clientRegistrationId,
                Authentication principal,
                HttpServletRequest request,
                HttpServletResponse response) {}
    }
}
