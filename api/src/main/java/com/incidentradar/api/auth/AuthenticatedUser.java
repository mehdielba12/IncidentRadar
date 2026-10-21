package com.incidentradar.api.auth;

import com.incidentradar.common.user.Role;

/**
 * Principal of an authenticated request, resolved from the access token and the database. Every query a
 * user makes is limited to {@code organizationId}.
 */
public record AuthenticatedUser(long id, long organizationId, String email, Role role) {}
