package com.incidentradar.api.organization;

import com.incidentradar.api.user.MaxBytes;
import com.incidentradar.api.user.UserService;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A new organization and its first administrator. */
public record SignupRequest(
        @NotBlank @Size(max = 100) String organizationName,
        @NotBlank @Size(max = 120) String fullName,
        @NotBlank @Email @Size(max = 255) String email,

        @NotNull @Size(min = UserService.PASSWORD_MIN_LENGTH) @MaxBytes(UserService.PASSWORD_MAX_BYTES)
        String password) {}
