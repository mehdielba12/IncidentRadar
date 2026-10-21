package com.incidentradar.api.ingest;

import com.incidentradar.api.ratelimit.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates ingestion requests by their {@code X-Ingestion-Key} header (or {@code Authorization: Bearer ir_…},
 * for OpenTelemetry tools that only set that header), then applies the per-key rate limit and the body size limit.
 *
 * <p>Requests without a valid key continue unauthenticated and are rejected with 401 by the
 * security chain. Not a Spring bean on purpose: it must only run in the ingestion chain.
 */
public class IngestionKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Ingestion-Key";

    private final IngestionKeyAuthenticator authenticator;
    private final RateLimiter rateLimiter;
    private final RateLimiter.Limit limit;
    private final long maxBodyBytes;

    public IngestionKeyFilter(
            IngestionKeyAuthenticator authenticator,
            RateLimiter rateLimiter,
            RateLimiter.Limit limit,
            long maxBodyBytes) {
        this.authenticator = authenticator;
        this.rateLimiter = rateLimiter;
        this.limit = limit;
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var principal = authenticator.authenticate(key(request));
        if (principal.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        var decision = rateLimiter.tryAcquire("ingest:" + principal.get().keyPrefix(), limit);
        if (!decision.allowed()) {
            response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
            reject(response, HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded");
            return;
        }
        if (request.getContentLengthLong() > maxBodyBytes) {
            reject(response, HttpStatus.CONTENT_TOO_LARGE, "Request body exceeds " + maxBodyBytes + " bytes");
            return;
        }

        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                principal.get(), null, List.of(new SimpleGrantedAuthority("ROLE_INGEST")));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static String key(HttpServletRequest request) {
        String key = request.getHeader(HEADER);
        String authorization = request.getHeader("Authorization");
        if (key == null && authorization != null && authorization.startsWith("Bearer ir_")) {
            return authorization.substring("Bearer ".length());
        }
        return key;
    }

    private static void reject(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter()
                .write("{\"status\":%d,\"title\":\"%s\",\"detail\":\"%s\"}"
                        .formatted(status.value(), status.getReasonPhrase(), detail));
    }
}
