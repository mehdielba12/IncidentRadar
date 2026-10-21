package com.incidentradar.api.organization;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.organization.OrganizationDtos.NotificationSettings;
import com.incidentradar.api.organization.OrganizationDtos.NotificationSettingsRequest;
import com.incidentradar.api.organization.OrganizationDtos.OrganizationResponse;
import com.incidentradar.api.organization.OrganizationDtos.RenameRequest;
import com.incidentradar.api.organization.OrganizationDtos.SsoDomainRequest;
import com.incidentradar.api.organization.OrganizationDtos.StatusPageRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's organization: everyone reads its name, administrators manage it. */
@RestController
@RequestMapping("/api/organization")
public class OrganizationController {

    private final OrganizationService organizations;

    public OrganizationController(OrganizationService organizations) {
        this.organizations = organizations;
    }

    @GetMapping
    public OrganizationResponse get(@AuthenticationPrincipal AuthenticatedUser user) {
        return organizations.get(user.organizationId());
    }

    @PutMapping
    @PreAuthorize("hasRole('ADMIN')")
    public OrganizationResponse rename(
            @Valid @RequestBody RenameRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return organizations.rename(admin.organizationId(), request.name());
    }

    @PutMapping("/sso-domain")
    @PreAuthorize("hasRole('ADMIN')")
    public OrganizationResponse claimSsoDomain(
            @Valid @RequestBody SsoDomainRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return organizations.claimSsoDomain(admin.organizationId(), admin.id(), request.domain());
    }

    @PutMapping("/status-page")
    @PreAuthorize("hasRole('ADMIN')")
    public OrganizationResponse statusPage(
            @Valid @RequestBody StatusPageRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return organizations.statusPage(admin.organizationId(), request.enabled(), request.slug());
    }

    /** Webhook URLs often embed a token (Slack, Teams): administrators only. */
    @GetMapping("/notifications")
    @PreAuthorize("hasRole('ADMIN')")
    public NotificationSettings notifications(@AuthenticationPrincipal AuthenticatedUser admin) {
        return organizations.notifications(admin.organizationId());
    }

    @PutMapping("/notifications")
    @PreAuthorize("hasRole('ADMIN')")
    public NotificationSettings updateNotifications(
            @Valid @RequestBody NotificationSettingsRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return organizations.updateNotifications(admin.organizationId(), request);
    }
}
