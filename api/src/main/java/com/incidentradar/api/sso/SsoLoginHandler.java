package com.incidentradar.api.sso;

import com.incidentradar.api.auth.JwtService;
import com.incidentradar.api.auth.SessionCookie;
import com.incidentradar.api.sso.SsoAccountService.Refusal;
import com.incidentradar.api.sso.SsoAccountService.RefusedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

/**
 * Ends an SSO sign-in: the provider's answer has been checked by Spring Security (state, PKCE, ID token
 * signature, issuer, audience, nonce); the person's account is found or created, and the browser gets the same
 * session cookie as after a password login, then goes back to the UI. Failures go back to the login page with
 * a reason, never with the provider's raw message.
 */
@Component
class SsoLoginHandler implements AuthenticationSuccessHandler, AuthenticationFailureHandler {

    private static final Logger log = LoggerFactory.getLogger(SsoLoginHandler.class);

    private final SsoAccountService accounts;
    private final SsoRegistrations registrations;
    private final JwtService jwt;
    private final SessionCookie sessionCookie;
    private final SsoProperties properties;

    SsoLoginHandler(
            SsoAccountService accounts,
            SsoRegistrations registrations,
            JwtService jwt,
            SessionCookie sessionCookie,
            SsoProperties properties) {
        this.accounts = accounts;
        this.registrations = registrations;
        this.jwt = jwt;
        this.sessionCookie = sessionCookie;
        this.properties = properties;
    }

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        if (!(authentication instanceof OAuth2AuthenticationToken token)
                || !(token.getPrincipal() instanceof OidcUser oidc)) {
            fail(response, Refusal.PROVIDER_ERROR);
            return;
        }
        String provider = token.getAuthorizedClientRegistrationId();
        var settings = registrations.provider(provider);
        boolean verified = Boolean.TRUE.equals(oidc.getEmailVerified()) || (settings != null && settings.trustEmail());
        try {
            var user = accounts.signIn(new SsoAccountService.Identity(
                    provider, oidc.getSubject(), oidc.getEmail(), verified, oidc.getFullName()));
            var session = jwt.issue(user);
            response.addHeader(
                    HttpHeaders.SET_COOKIE, sessionCookie.create(session.accessToken(), session.expiresIn()));
            response.sendRedirect(properties.publicUrl() + "/");
        } catch (RefusedException e) {
            fail(response, e.refusal());
        }
    }

    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        log.warn("SSO sign-in failed: {}", exception.getMessage());
        fail(response, Refusal.PROVIDER_ERROR);
    }

    private void fail(HttpServletResponse response, Refusal refusal) throws IOException {
        response.sendRedirect(
                properties.publicUrl() + "/?sso_error=" + refusal.name().toLowerCase(Locale.ROOT));
    }
}
