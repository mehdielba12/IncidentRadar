package com.incidentradar.api.auth;

import com.incidentradar.api.demo.DemoProperties;
import com.incidentradar.api.organization.OrganizationDtos.OrganizationResponse;
import com.incidentradar.api.organization.OrganizationService;
import com.incidentradar.api.organization.SignupRequest;
import com.incidentradar.api.ratelimit.RateLimiter;
import com.incidentradar.api.sso.SsoRegistrations;
import com.incidentradar.api.user.UserResponse;
import com.incidentradar.api.user.UserService;
import com.incidentradar.common.user.Role;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    /** The signed-in user and their organization. */
    public record Me(
            long id,
            String email,
            String fullName,
            Role role,
            boolean active,
            Instant createdAt,
            String locale,
            String theme,
            OrganizationResponse organization) {

        public static Me of(UserResponse u, OrganizationResponse organization) {
            return new Me(
                    u.id(),
                    u.email(),
                    u.fullName(),
                    u.role(),
                    u.active(),
                    u.createdAt(),
                    u.locale(),
                    u.theme(),
                    organization);
        }
    }

    /** What the login page offers. */
    public record Options(boolean signupEnabled, List<SsoRegistrations.ProviderInfo> ssoProviders) {}

    /** Per client address: enough for a team to try, not to mass-create organizations. */
    static final RateLimiter.Limit SIGNUPS_PER_ADDRESS = new RateLimiter.Limit(5, Duration.ofHours(1));

    private final AuthService authService;
    private final UserService userService;
    private final OrganizationService organizations;
    private final JwtService jwt;
    private final SessionCookie sessionCookie;
    private final RateLimiter limiter;
    private final SsoRegistrations sso;
    private final DemoProperties demo;
    private final boolean signupEnabled;

    public AuthController(
            AuthService authService,
            UserService userService,
            OrganizationService organizations,
            JwtService jwt,
            SessionCookie sessionCookie,
            RateLimiter limiter,
            SsoRegistrations sso,
            DemoProperties demo,
            @Value("${incidentradar.signup.enabled:true}") boolean signupEnabled) {
        this.authService = authService;
        this.userService = userService;
        this.organizations = organizations;
        this.jwt = jwt;
        this.sessionCookie = sessionCookie;
        this.limiter = limiter;
        this.sso = sso;
        this.demo = demo;
        this.signupEnabled = signupEnabled;
    }

    @Operation(
            summary = "What the login page offers",
            security = {})
    @GetMapping("/options")
    public Options options() {
        return new Options(signupEnabled, sso.providers());
    }

    /**
     * Opens a session: the token is set as an HttpOnly cookie for the browser, and returned in the
     * body for API clients that send it as a Bearer header.
     */
    @Operation(
            summary = "Log in",
            description = "5 failed attempts per account, then 1 every 3 min (429).",
            security = {})
    @PostMapping("/login")
    public TokenResponse login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
        var token = authService.login(request, http.getRemoteAddr());
        response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.create(token.accessToken(), token.expiresIn()));
        return token;
    }

    /** Creates an organization and its first administrator, and signs them in. */
    @Operation(
            summary = "Sign up: new organization and its administrator",
            description = "Requires the X-Requested-With header; 5 per hour per client address (429).",
            security = {})
    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse signup(
            @Valid @RequestBody SignupRequest request, HttpServletRequest http, HttpServletResponse response) {
        if (!signupEnabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        // Another site cannot send this header: it cannot sign a visitor into an organization it controls.
        if (!SessionCookie.CSRF_VALUE.equals(http.getHeader(SessionCookie.CSRF_HEADER))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing " + SessionCookie.CSRF_HEADER + " header");
        }
        var decision = limiter.tryAcquire("signup:addr:" + http.getRemoteAddr(), SIGNUPS_PER_ADDRESS);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-ups, try again later") {
                @Override
                public HttpHeaders getHeaders() {
                    var headers = new HttpHeaders();
                    headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
                    return headers;
                }
            };
        }
        var token = jwt.issue(organizations.signUp(request));
        response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.create(token.accessToken(), token.expiresIn()));
        return token;
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal AuthenticatedUser user, HttpServletResponse response) {
        // Demo visitors share one account: revoking its tokens would sign every other visitor out.
        if (!demo.isVisitor(user.email())) {
            authService.logout(user.id());
        }
        response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.clear());
    }

    @GetMapping("/me")
    public Me me(@AuthenticationPrincipal AuthenticatedUser user) {
        return Me.of(userService.get(user.organizationId(), user.id()), organizations.get(user.organizationId()));
    }
}
