package com.incidentradar.common.incident;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * A detection rule, applied to every active service of its organization. Each organization has its own copy
 * of the rules ({@link DefaultRules}), tuned by its administrators.
 */
@Entity
@Table(name = "alert_rules")
public class AlertRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private long organizationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private RuleType type;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private double threshold;

    @Column(name = "window_seconds", nullable = false)
    private int windowSeconds;

    @Column(name = "min_requests", nullable = false)
    private int minRequests;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Severity severity;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Steps to follow when the rule opens an incident, one per line. */
    @Column(nullable = false)
    private String runbook = "";

    protected AlertRule() {
        // for JPA
    }

    public void update(double threshold, int windowSeconds, int minRequests, Severity severity, boolean enabled) {
        this.threshold = threshold;
        this.windowSeconds = windowSeconds;
        this.minRequests = minRequests;
        this.severity = severity;
        this.enabled = enabled;
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public long getOrganizationId() {
        return organizationId;
    }

    public RuleType getType() {
        return type;
    }

    public String getName() {
        return name;
    }

    public double getThreshold() {
        return threshold;
    }

    public int getWindowSeconds() {
        return windowSeconds;
    }

    public int getMinRequests() {
        return minRequests;
    }

    public Severity getSeverity() {
        return severity;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getRunbook() {
        return runbook;
    }

    public void setRunbook(String runbook) {
        this.runbook = runbook;
        this.updatedAt = Instant.now();
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
