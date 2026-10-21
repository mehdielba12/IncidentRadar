package com.incidentradar.api.apikey;

import com.incidentradar.api.ratelimit.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates {@code Authorization: Bearer irk_…} requests with an API key (other bearer tokens are left to the JWT
 * resource server). An invalid key answers 401; each key may make 120 requests a minute (429 beyond).
 */
public class ApiKeyFilter extends OncePerRequestFilter {

    /** Request attribute holding the {@link ApiKeyService.KeyPrincipal}, read by the audit log. */
    public static final String ATTRIBUTE = "com.incidentradar.api.apikey";

    static final RateLimiter.Limit PER_KEY = new RateLimiter.Limit(120, Duration.ofMinutes(1));

    private final ApiKeyService keys;
    private final RateLimiter limiter;

    public ApiKeyFilter(ApiKeyService keys, RateLimiter limiter) {
        this.keys = keys;
        this.limiter = limiter;
    }

    /** The raw key of the request, or null when it carries none. */
    static String key(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = header.substring(7).strip();
        return token.startsWith(ApiKeyService.PREFIX) ? token : null;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return key(request) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var principal = keys.authenticate(key(request));
        if (principal.isEmpty()) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid API key");
            return;
        }
        var decision = limiter.tryAcquire("apikey:" + principal.get().keyId(), PER_KEY);
        if (!decision.allowed()) {
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
            response.sendError(429, "Too many requests for this API key");
            return;
        }
        var user = principal.get().user();
        var authentication = new UsernamePasswordAuthenticationToken(
                user,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name())));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        request.setAttribute(ATTRIBUTE, principal.get());
        chain.doFilter(request, response);
    }
}
