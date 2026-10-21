package com.incidentradar.api.user;

import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import java.time.Instant;

/**
 * @param locale preferred interface language, null to follow the browser
 * @param theme  preferred theme, null to follow the browser
 */
public record UserResponse(
        long id,
        String email,
        String fullName,
        Role role,
        boolean active,
        Instant createdAt,
        String locale,
        String theme) {

    public static UserResponse from(User user) {
        return new UserResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getRole(),
                user.isActive(),
                user.getCreatedAt(),
                user.getLocale(),
                user.getTheme());
    }
}
