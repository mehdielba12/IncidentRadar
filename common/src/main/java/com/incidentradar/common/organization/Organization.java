package com.incidentradar.common.organization;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * A tenant: its users, services and alert rules are visible to it alone. Created by sign-up (its first
 * user becomes its administrator); the organization with id {@value #DEFAULT_ID} holds the data that
 * existed before multi-tenancy, the bootstrap administrator and the demo.
 */
@Entity
@Table(name = "organizations")
public class Organization {

    public static final long DEFAULT_ID = 1;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "webhook_url")
    private String webhookUrl;

    @Column(name = "webhook_secret")
    private String webhookSecret;

    /** Comma-separated recipients of incident emails. */
    @Column(name = "notify_emails")
    private String notifyEmails;

    /** People signing in with SSO for the first time with an address of this domain join this organization. */
    @Column(name = "sso_domain")
    private String ssoDomain;

    @Column(name = "oncall_rotation_days", nullable = false)
    private int oncallRotationDays = 7;

    /** Start of the first on-call shift. */
    @Column(name = "oncall_anchor", nullable = false)
    private Instant oncallAnchor = Instant.parse("2026-01-05T08:00:00Z");

    @Column(name = "escalation_enabled", nullable = false)
    private boolean escalationEnabled;

    @Column(name = "escalation_minutes", nullable = false)
    private int escalationMinutes = 15;

    @Column(name = "status_page_enabled", nullable = false)
    private boolean statusPageEnabled;

    @Column(name = "status_page_slug")
    private String statusPageSlug;

    @Column(name = "slack_signing_secret")
    private String slackSigningSecret;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected Organization() {
        // for JPA
    }

    public Organization(String name) {
        this.name = name;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getWebhookUrl() {
        return webhookUrl;
    }

    public String getWebhookSecret() {
        return webhookSecret;
    }

    public String getNotifyEmails() {
        return notifyEmails;
    }

    public void setNotifications(String webhookUrl, String webhookSecret, String notifyEmails) {
        this.webhookUrl = webhookUrl;
        this.webhookSecret = webhookSecret;
        this.notifyEmails = notifyEmails;
    }

    public String getSsoDomain() {
        return ssoDomain;
    }

    public void setSsoDomain(String ssoDomain) {
        this.ssoDomain = ssoDomain;
    }

    public int getOncallRotationDays() {
        return oncallRotationDays;
    }

    public Instant getOncallAnchor() {
        return oncallAnchor;
    }

    public boolean isEscalationEnabled() {
        return escalationEnabled;
    }

    public int getEscalationMinutes() {
        return escalationMinutes;
    }

    public void setOnCall(int rotationDays, Instant anchor, boolean escalationEnabled, int escalationMinutes) {
        this.oncallRotationDays = rotationDays;
        this.oncallAnchor = anchor;
        this.escalationEnabled = escalationEnabled;
        this.escalationMinutes = escalationMinutes;
    }

    public boolean isStatusPageEnabled() {
        return statusPageEnabled;
    }

    public String getStatusPageSlug() {
        return statusPageSlug;
    }

    public void setStatusPage(boolean enabled, String slug) {
        this.statusPageEnabled = enabled;
        this.statusPageSlug = slug;
    }

    public String getSlackSigningSecret() {
        return slackSigningSecret;
    }

    public void setSlackSigningSecret(String slackSigningSecret) {
        this.slackSigningSecret = slackSigningSecret;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
