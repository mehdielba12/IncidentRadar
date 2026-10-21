package com.incidentradar.api.demo;

import com.incidentradar.api.auth.JwtService;
import com.incidentradar.api.auth.SessionCookie;
import com.incidentradar.api.auth.TokenResponse;
import com.incidentradar.api.ratelimit.RateLimiter;
import com.incidentradar.common.user.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Public demo: a read-only visitor session, and a button that breaks the demo shop for two minutes. */
@RestController
@RequestMapping("/api/demo")
public class DemoController {

    public record StartRequest(@NotNull DemoScenario scenario) {}

    /** Per client address: enough to try the demo, not to keep the shared demo broken. */
    static final RateLimiter.Limit SESSIONS_PER_ADDRESS = new RateLimiter.Limit(10, Duration.ofMinutes(1));

    static final RateLimiter.Limit FAILURES_PER_ADDRESS = new RateLimiter.Limit(3, Duration.ofHours(1));

    private final DemoService demo;
    private final DemoProperties properties;
    private final UserRepository users;
    private final JwtService jwt;
    private final SessionCookie sessionCookie;
    private final RateLimiter limiter;

    public DemoController(
            DemoService demo,
            DemoProperties properties,
            UserRepository users,
            JwtService jwt,
            SessionCookie sessionCookie,
            RateLimiter limiter) {
        this.demo = demo;
        this.properties = properties;
        this.users = users;
        this.jwt = jwt;
        this.sessionCookie = sessionCookie;
        this.limiter = limiter;
    }

    @Operation(
            summary = "Whether the public demo is enabled, and the failure in progress",
            security = {})
    @GetMapping
    public DemoService.Status status() {
        return demo.status();
    }

    /** Opens a session on the read-only visitor account, without a password. */
    @Operation(
            summary = "Visitor session (read-only)",
            security = {})
    @PostMapping("/session")
    public TokenResponse session(HttpServletRequest http, HttpServletResponse response) {
        if (!properties.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        // A custom header another site cannot send without CORS approval: no forced visitor session (login CSRF).
        if (!SessionCookie.CSRF_VALUE.equals(http.getHeader(SessionCookie.CSRF_HEADER))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing " + SessionCookie.CSRF_HEADER + " header");
        }
        limit("demo:session:" + http.getRemoteAddr(), SESSIONS_PER_ADDRESS);
        var visitor = users.findByEmail(properties.visitorEmail())
                .filter(u -> u.isActive())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Demo not ready"));
        var token = jwt.issue(visitor);
        response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.create(token.accessToken(), token.expiresIn()));
        return token;
    }

    /**
     * Breaks the demo catalogue for a few minutes. Any signed-in user may do it, the visitor included: it
     * only touches the demo service, whose address is configured, never a value from the request.
     */
    @Operation(summary = "Start a failure on the demo service (one at a time, then a pause)")
    @PostMapping("/failures")
    @PreAuthorize("isAuthenticated()")
    public DemoService.Run start(@RequestBody StartRequest request, HttpServletRequest http) {
        if (!properties.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (request == null || request.scenario() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "scenario is required");
        }
        // Counted only once a failure really starts: clicking while another one runs costs nothing.
        String key = "demo:failure:" + http.getRemoteAddr();
        reject(limiter.check(key, FAILURES_PER_ADDRESS));
        var run = demo.start(request.scenario());
        limiter.tryAcquire(key, FAILURES_PER_ADDRESS);
        return run;
    }

    private void limit(String key, RateLimiter.Limit limit) {
        reject(limiter.tryAcquire(key, limit));
    }

    private static void reject(RateLimiter.Decision decision) {
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests") {
                @Override
                public HttpHeaders getHeaders() {
                    var headers = new HttpHeaders();
                    headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
                    return headers;
                }
            };
        }
    }
}
