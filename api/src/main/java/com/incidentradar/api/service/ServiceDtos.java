package com.incidentradar.api.service;

import com.incidentradar.common.service.Environment;
import com.incidentradar.common.service.IngestionKey;
import com.incidentradar.common.service.MonitoredService;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;

/** Request and response bodies of the services API. */
public final class ServiceDtos {

    private ServiceDtos() {}

    public record ServiceResponse(
            long id, String name, String description, Environment environment, boolean active, Instant createdAt) {

        static ServiceResponse from(MonitoredService s) {
            return new ServiceResponse(
                    s.getId(), s.getName(), s.getDescription(), s.getEnvironment(), s.isActive(), s.getCreatedAt());
        }
    }

    public record CreateServiceRequest(
            @NotNull
            @Pattern(
                    regexp = "[a-z0-9][a-z0-9-]{1,59}",
                    message = "lowercase letters, digits and dashes, 2 to 60 characters")
            String name,

            @Size(max = 500) String description,
            @NotNull Environment environment) {}

    /** Partial update: null fields are left unchanged. The name is immutable (it identifies the service). */
    public record UpdateServiceRequest(@Size(max = 500) String description, Environment environment, Boolean active) {}

    public record KeyResponse(long id, String prefix, Instant createdAt, Instant revokedAt) {

        static KeyResponse from(IngestionKey k) {
            return new KeyResponse(k.getId(), k.getPrefix(), k.getCreatedAt(), k.getRevokedAt());
        }
    }

    /** Returned once, when the key is created: the full key is never stored or shown again. */
    public record CreatedKeyResponse(long id, String prefix, String key, Instant createdAt) {}
}
