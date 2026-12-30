package com.incidentradar.api.user;

import com.incidentradar.common.user.Role;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Partial update: null fields are left unchanged. */
public record UpdateUserRequest(
        @Size(min = 1, max = 120) @Pattern(regexp = ".*\\S.*", message = "must not be blank")
        String fullName,

        Role role,
        Boolean active,

        @Size(min = UserService.PASSWORD_MIN_LENGTH) @MaxBytes(UserService.PASSWORD_MAX_BYTES)
        String password) {}
