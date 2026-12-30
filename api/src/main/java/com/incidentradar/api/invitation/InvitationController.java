package com.incidentradar.api.invitation;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.auth.JwtService;
import com.incidentradar.api.auth.SessionCookie;
import com.incidentradar.api.auth.TokenResponse;
import com.incidentradar.api.ratelimit.RateLimiter;
import com.incidentradar.api.user.MaxBytes;
import com.incidentradar.api.user.UserService;
import com.incidentradar.common.user.Role;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/invitations")
public class InvitationController {

    public record InviteRequest(
            @NotBlank @Email @Size(max = 255) String email,
            @NotNull Role role) {}

    public record AcceptRequest(
            @NotBlank @Size(max = 200) String token,
            @NotBlank @Size(max = 120) String fullName,

            @NotNull @Size(min = UserService.PASSWORD_MIN_LENGTH) @MaxBytes(UserService.PASSWORD_MAX_BYTES)
            String password) {}

    /** Per client address: links are long random secrets, this only stops hammering. */
    static final RateLimiter.Limit ACCEPTS_PER_ADDRESS = new RateLimiter.Limit(20, Duration.ofMinutes(10));

    private final InvitationService invitations;
    private final JwtService jwt;
    private final SessionCookie sessionCookie;
    private final RateLimiter limiter;

    public InvitationController(
            InvitationService invitations, JwtService jwt, SessionCookie sessionCookie, RateLimiter limiter) {
        this.invitations = invitations;
        this.jwt = jwt;
        this.sessionCookie = sessionCookie;
        this.limiter = limiter;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public InvitationService.Created invite(
            @Valid @RequestBody InviteRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return invitations.invite(admin.organizationId(), admin.id(), request.email(), request.role());
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public List<InvitationService.Invitation> list(@AuthenticationPrincipal AuthenticatedUser admin) {
        return invitations.list(admin.organizationId());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void revoke(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser admin) {
        invitations.revoke(admin.organizationId(), id);
    }

    @Operation(
            summary = "What an invitation link offers (410 when invalid, used or expired)",
            security = {})
    @GetMapping("/accept/{token}")
    public InvitationService.Preview preview(@PathVariable String token, HttpServletRequest http) {
        limit(http);
        return invitations.preview(token);
    }

    @Operation(
            summary = "Accept an invitation: creates the account and signs it in",
            security = {})
    @PostMapping("/accept")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse accept(
            @Valid @RequestBody AcceptRequest request, HttpServletRequest http, HttpServletResponse response) {
        if (!SessionCookie.CSRF_VALUE.equals(http.getHeader(SessionCookie.CSRF_HEADER))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing " + SessionCookie.CSRF_HEADER + " header");
        }
        limit(http);
        var token = jwt.issue(invitations.accept(request.token(), request.fullName(), request.password()));
        response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.create(token.accessToken(), token.expiresIn()));
        return token;
    }

    private void limit(HttpServletRequest http) {
        var decision = limiter.tryAcquire("invite:addr:" + http.getRemoteAddr(), ACCEPTS_PER_ADDRESS);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts, try again later");
        }
    }
}
