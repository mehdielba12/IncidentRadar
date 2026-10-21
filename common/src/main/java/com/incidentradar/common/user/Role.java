package com.incidentradar.common.user;

public enum Role {
    /** Manages accounts, services, ingestion keys and alert rules. */
    ADMIN,
    /** Views, takes ownership of, comments on and resolves incidents. */
    DEVELOPER,
    /** Read-only access to dashboards and incidents. */
    VIEWER
}
