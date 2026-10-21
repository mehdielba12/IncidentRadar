package com.incidentradar.api.organization;

import com.incidentradar.common.organization.Organization;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class OrganizationDtos {

    private OrganizationDtos() {}

    /** @param ssoDomain email domain whose people join this organization at their first SSO sign-in */
    public record OrganizationResponse(
            long id,
            String name,
            String ssoDomain,
            boolean statusPageEnabled,
            String statusPageSlug,
            Instant createdAt) {
        static OrganizationResponse from(Organization o) {
            return new OrganizationResponse(
                    o.getId(),
                    o.getName(),
                    o.getSsoDomain(),
                    o.isStatusPageEnabled(),
                    o.getStatusPageSlug(),
                    o.getCreatedAt());
        }
    }

    /** The public status page at /status/{slug}. */
    public record StatusPageRequest(
            boolean enabled,

            @Pattern(regexp = "^$|^[a-z0-9][a-z0-9-]{2,59}$", message = "3 to 60 lowercase letters, digits and dashes")
            String slug) {}

    /** An empty domain releases the claim. */
    public record SsoDomainRequest(
            @Size(max = 255)
            @Pattern(
                    regexp = "^$|^(?=.{3,255}$)([a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,63}$",
                    message = "must be a domain name")
            String domain) {}

    public record RenameRequest(@NotBlank @Size(max = 100) String name) {}

    /**
     * Where the organization's incident notifications go. The webhook secret is never sent back: only
     * whether one is set.
     */
    public record NotificationSettings(
            String webhookUrl, boolean webhookSecretSet, List<String> emails, boolean slackSigningSecretSet) {}

    /**
     * @param webhookSecret null keeps the current secret, an empty string removes it
     */
    public record NotificationSettingsRequest(
            @Size(max = 500) @Pattern(regexp = "^$|^https?://\\S+$", message = "must be an http(s) URL")
            String webhookUrl,

            @Size(max = 200) String webhookSecret,
            @Size(max = 10) List<@NotBlank @Email @Size(max = 255) String> emails,

            /** Signing secret of the organization's Slack app (buttons in Slack); null keeps it, "" removes it. */
            @Size(max = 200) String slackSigningSecret) {}
}
