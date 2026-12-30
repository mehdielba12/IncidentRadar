package com.incidentradar.api.user;

import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import com.incidentradar.common.user.UserRepository;
import java.util.List;
import java.util.Locale;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class UserService {

    public static final int PASSWORD_MIN_LENGTH = 12;
    /** Limit of BCrypt. */
    public static final int PASSWORD_MAX_BYTES = 72;

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserRepository users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    /** The accounts of one organization: administrators never see or touch another organization's. */
    @Transactional(readOnly = true)
    public List<UserResponse> list(long organizationId) {
        return users.findByOrganizationIdOrderById(organizationId).stream()
                .map(UserResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public UserResponse get(long organizationId, long id) {
        return UserResponse.from(find(organizationId, id));
    }

    @Transactional
    public UserResponse create(long organizationId, CreateUserRequest request) {
        String email = request.email().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(email)) {
            throw emailInUse();
        }
        var user = new User(
                organizationId,
                email,
                request.fullName().strip(),
                passwordEncoder.encode(request.password()),
                request.role());
        try {
            return UserResponse.from(users.saveAndFlush(user));
        } catch (DataIntegrityViolationException e) {
            // Concurrent creation with the same email: the unique index is the final guard.
            throw emailInUse();
        }
    }

    @Transactional
    public UserResponse update(long organizationId, long id, UpdateUserRequest request, long actingAdminId) {
        var user = find(organizationId, id);

        // An admin cannot lock themselves out, which could leave the instance without an admin.
        boolean selfLockout =
                Boolean.FALSE.equals(request.active()) || (request.role() != null && request.role() != Role.ADMIN);
        if (id == actingAdminId && selfLockout) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "You cannot demote or deactivate yourself");
        }

        boolean revokeSessions = false;
        if (request.fullName() != null) {
            user.setFullName(request.fullName().strip());
        }
        if (request.role() != null && request.role() != user.getRole()) {
            user.setRole(request.role());
            revokeSessions = true;
        }
        if (request.active() != null && request.active() != user.isActive()) {
            user.setActive(request.active());
            revokeSessions = true;
        }
        if (request.password() != null) {
            user.setPasswordHash(passwordEncoder.encode(request.password()));
            revokeSessions = true;
        }
        // Security-relevant changes end the user's existing sessions.
        if (revokeSessions) {
            user.revokeTokens();
        }
        return UserResponse.from(user);
    }

    private User find(long organizationId, long id) {
        return users.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }

    private static ResponseStatusException emailInUse() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Email already in use");
    }
}
