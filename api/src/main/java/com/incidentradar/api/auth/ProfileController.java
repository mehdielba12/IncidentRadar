package com.incidentradar.api.auth;

import com.incidentradar.api.demo.DemoProperties;
import com.incidentradar.api.organization.OrganizationService;
import com.incidentradar.api.ratelimit.RateLimiter;
import com.incidentradar.api.user.MaxBytes;
import com.incidentradar.api.user.UserResponse;
import com.incidentradar.api.user.UserService;
import com.incidentradar.common.user.UserRepository;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** What every user manages for themselves: name, preferences, password. */
@RestController
@RequestMapping("/api/auth")
public class ProfileController {

    /**
     * @param locale an empty string follows the browser again
     * @param theme  an empty string follows the browser again
     */
    public record ProfileRequest(
            @Size(min = 1, max = 120) String fullName,
            @Pattern(regexp = "^$|^(fr|en)$") String locale,
            @Pattern(regexp = "^$|^(light|dark|system)$") String theme) {}

    public record PasswordRequest(
            @NotBlank @Size(max = 128) String currentPassword,

            @NotNull @Size(min = UserService.PASSWORD_MIN_LENGTH) @MaxBytes(UserService.PASSWORD_MAX_BYTES)
            String newPassword) {}

    /** Guessing the current password from a stolen session must be slow. */
    static final RateLimiter.Limit PASSWORD_ATTEMPTS = new RateLimiter.Limit(5, Duration.ofMinutes(15));

    private final UserRepository users;
    private final OrganizationService organizations;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwt;
    private final SessionCookie sessionCookie;
    private final RateLimiter limiter;
    private final DemoProperties demo;

    public ProfileController(
            UserRepository users,
            OrganizationService organizations,
            PasswordEncoder passwordEncoder,
            JwtService jwt,
            SessionCookie sessionCookie,
            RateLimiter limiter,
            DemoProperties demo) {
        this.users = users;
        this.organizations = organizations;
        this.passwordEncoder = passwordEncoder;
        this.jwt = jwt;
        this.sessionCookie = sessionCookie;
        this.limiter = limiter;
        this.demo = demo;
    }

    @PatchMapping("/me")
    @Transactional
    public AuthController.Me update(
            @Valid @RequestBody ProfileRequest request, @AuthenticationPrincipal AuthenticatedUser principal) {
        var user = users.findById(principal.id()).orElseThrow();
        if (demo.isVisitor(principal.email())) {
            // Shared by every visitor: a name typed by one would be shown to all. Language and theme stay in the
            // browser.
            if (request.fullName() != null) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "The demo account cannot be changed");
            }
            return AuthController.Me.of(UserResponse.from(user), organizations.get(principal.organizationId()));
        }
        if (request.fullName() != null) {
            if (request.fullName().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fullName must not be blank");
            }
            user.setFullName(request.fullName().strip());
        }
        if (request.locale() != null) {
            user.setLocale(request.locale().isEmpty() ? null : request.locale());
        }
        if (request.theme() != null) {
            user.setTheme(request.theme().isEmpty() ? null : request.theme());
        }
        return AuthController.Me.of(UserResponse.from(user), organizations.get(principal.organizationId()));
    }

    /**
     * Changes the password after checking the current one. Every other session ends (token version); this one
     * continues with a new token. Not transactional: a failed attempt must still count against the limit.
     */
    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(
            @Valid @RequestBody PasswordRequest request,
            @AuthenticationPrincipal AuthenticatedUser principal,
            HttpServletResponse response) {
        String key = "password:user:" + principal.id();
        var decision = limiter.check(key, PASSWORD_ATTEMPTS);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts, try again later") {
                @Override
                public HttpHeaders getHeaders() {
                    var headers = new HttpHeaders();
                    headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
                    return headers;
                }
            };
        }
        var user = users.findById(principal.id()).orElseThrow();
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            limiter.tryAcquire(key, PASSWORD_ATTEMPTS);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The current password is incorrect");
        }
        limiter.reset(key);
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        user.revokeTokens();
        user = users.saveAndFlush(user);
        var token = jwt.issue(user);
        response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.create(token.accessToken(), token.expiresIn()));
    }
}
