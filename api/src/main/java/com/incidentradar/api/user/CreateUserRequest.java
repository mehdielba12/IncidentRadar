package com.incidentradar.api.user;

import com.incidentradar.common.user.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateUserRequest(
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(max = 120) String fullName,
        @NotNull Role role,

        @NotNull @Size(min = UserService.PASSWORD_MIN_LENGTH) @MaxBytes(UserService.PASSWORD_MAX_BYTES)
        String password) {}
