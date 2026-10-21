package com.incidentradar.api.auth;

import com.incidentradar.common.user.User;
import com.incidentradar.common.user.UserRepository;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginThrottle throttle;
    // Checked against when the email is unknown, so a failed login takes the
    // same time whether or not the account exists.
    private final String dummyHash;

    public AuthService(
            UserRepository users, PasswordEncoder passwordEncoder, JwtService jwtService, LoginThrottle throttle) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.throttle = throttle;
        this.dummyHash = passwordEncoder.encode("dummy-password-for-constant-time");
    }

    /** Not transactional: the throttle's counters must be saved even when the login fails. */
    public TokenResponse login(LoginRequest request, String clientAddress) {
        String email = request.email().toLowerCase(Locale.ROOT);
        throttle.beforeAttempt(email, clientAddress);
        var user = users.findByEmail(email);
        boolean passwordOk = passwordEncoder.matches(
                request.password(), user.map(User::getPasswordHash).orElse(dummyHash));

        // One message for unknown email, wrong password and disabled account,
        // so the endpoint does not reveal which accounts exist.
        if (user.isEmpty() || !passwordOk || !user.get().isActive()) {
            throttle.failed(email);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        throttle.succeeded(email);
        return jwtService.issue(user.get());
    }

    /** Logs the user out of every session by revoking all their tokens. */
    @Transactional
    public void logout(long userId) {
        users.findById(userId).ifPresent(User::revokeTokens);
    }
}
