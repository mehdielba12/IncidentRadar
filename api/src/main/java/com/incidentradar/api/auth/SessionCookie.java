package com.incidentradar.api.auth;

import com.incidentradar.api.config.SecurityProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.stereotype.Component;

/**
 * The browser session: the access token travels in an {@code HttpOnly} cookie that page scripts
 * cannot read, so an XSS flaw could not steal it. API clients (curl, tests, CI) keep using the
 * {@code Authorization: Bearer} header.
 *
 * <p>Cross-site request forgery is blocked twice: the cookie is {@code SameSite=Strict}, and a
 * state-changing request authenticated by the cookie must carry the {@code X-Requested-With}
 * header, which another site cannot add without a CORS preflight that this API refuses.
 */
@Component
public class SessionCookie implements BearerTokenResolver {

    public static final String NAME = "ir_session";
    public static final String CSRF_HEADER = "X-Requested-With";
    public static final String CSRF_VALUE = "IncidentRadar";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    /** Where a session starts: a stale cookie (revoked or expired token) must never get in the way. */
    private static final Set<String> SESSION_START_PATHS =
            Set.of("/api/auth/login", "/api/auth/signup", "/api/invitations/accept");

    private final DefaultBearerTokenResolver headerResolver = new DefaultBearerTokenResolver();
    private final SecurityProperties properties;

    public SessionCookie(SecurityProperties properties) {
        this.properties = properties;
    }

    /** Set-Cookie header value carrying a new token. */
    public String create(String token, long maxAgeSeconds) {
        return cookie(token, Duration.ofSeconds(maxAgeSeconds));
    }

    /** Set-Cookie header value deleting the cookie. */
    public String clear() {
        return cookie("", Duration.ZERO);
    }

    private String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(properties.cookieSecure())
                .sameSite("Strict")
                .path("/api")
                .maxAge(maxAge)
                .build()
                .toString();
    }

    @Override
    public String resolve(HttpServletRequest request) {
        String fromHeader = headerResolver.resolve(request);
        if (fromHeader != null) {
            // An API key (irk_…) is not a JWT: ApiKeyFilter has authenticated the request already.
            return fromHeader.startsWith("irk_") ? null : fromHeader;
        }
        if (SESSION_START_PATHS.contains(request.getRequestURI())) {
            return null;
        }
        Optional<String> fromCookie = Optional.ofNullable(request.getCookies()).stream()
                .flatMap(Arrays::stream)
                .filter(c -> NAME.equals(c.getName()) && !c.getValue().isBlank())
                .map(Cookie::getValue)
                .findFirst();
        if (fromCookie.isEmpty()) {
            return null;
        }
        boolean safe = SAFE_METHODS.contains(request.getMethod());
        if (!safe && !CSRF_VALUE.equals(request.getHeader(CSRF_HEADER))) {
            return null; // treated as unauthenticated: 401
        }
        return fromCookie.get();
    }
}
