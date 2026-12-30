package com.incidentradar.api.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param cookieSecure send the session cookie over HTTPS only; enable whenever the UI is served over HTTPS
 */
@Validated
@ConfigurationProperties("incidentradar.security")
public record SecurityProperties(@Valid @NotNull Jwt jwt, List<String> corsAllowedOrigins, boolean cookieSecure) {

    public SecurityProperties {
        corsAllowedOrigins = corsAllowedOrigins == null ? List.of() : List.copyOf(corsAllowedOrigins);
        // The example value is public: anyone could sign a token with it. Tolerated on a local HTTP stack only.
        if (cookieSecure && jwt != null && jwt.secret() != null && jwt.secret().startsWith("replace-")) {
            throw new IllegalArgumentException("JWT_SECRET still has its example value: generate a random one");
        }
    }

    /**
     * @param secret HMAC-SHA256 signing key; at least 32 characters (256 bits)
     * @param ttl    lifetime of an access token
     */
    public record Jwt(
            @NotNull @Size(min = 32) String secret, @NotNull Duration ttl) {}
}
