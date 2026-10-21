package com.incidentradar.api.rule;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.common.incident.AlertRule;
import com.incidentradar.common.incident.AlertRuleRepository;
import com.incidentradar.common.incident.CustomKind;
import com.incidentradar.common.incident.RuleType;
import com.incidentradar.common.incident.Severity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The organization's alert rules: readable by everyone, tunable by its administrators. The worker reads them
 * on each run.
 */
@RestController
@RequestMapping("/api/rules")
public class RuleController {

    public record RuleResponse(
            long id,
            RuleType type,
            String name,
            double threshold,
            int windowSeconds,
            int minRequests,
            Severity severity,
            boolean enabled,
            String runbook,
            Instant updatedAt,
            /** custom rules only, null otherwise */
            CustomKind customKind,
            Long serviceId,
            String pattern,
            String logLevel) {

        static RuleResponse from(AlertRule r) {
            return new RuleResponse(
                    r.getId(),
                    r.getType(),
                    r.getName(),
                    r.getThreshold(),
                    r.getWindowSeconds(),
                    r.getMinRequests(),
                    r.getSeverity(),
                    r.isEnabled(),
                    r.getRunbook(),
                    r.getUpdatedAt(),
                    r.getCustomKind(),
                    r.getServiceId(),
                    r.getCustomKind() == null ? null : r.getPattern(),
                    r.getLogLevel());
        }
    }

    public record UpdateRuleRequest(
            @Positive double threshold,
            @Min(30) @Max(3600) int windowSeconds,
            @Min(1) @Max(100_000) int minRequests,
            @NotNull Severity severity,
            boolean enabled,
            /** Steps to follow, one per line; null keeps the current runbook. */
            @Size(max = 4000) String runbook) {}

    private final AlertRuleRepository rules;

    public RuleController(AlertRuleRepository rules) {
        this.rules = rules;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<RuleResponse> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return rules.findByOrganizationIdOrderById(user.organizationId()).stream()
                .filter(r -> !r.isArchived())
                .map(RuleResponse::from)
                .toList();
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public RuleResponse update(
            @PathVariable long id,
            @Valid @RequestBody UpdateRuleRequest request,
            @AuthenticationPrincipal AuthenticatedUser admin) {
        var rule = rules.findByIdAndOrganizationId(id, admin.organizationId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rule not found"));
        if (rule.getType() == RuleType.CUSTOM) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Custom rules are changed with PUT /api/rules/custom/{id}");
        }
        if (rule.getType() == RuleType.HIGH_ERROR_RATE && request.threshold() >= 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The error rate threshold is a ratio below 1");
        }
        if (rule.getType() == RuleType.ANOMALY && (request.threshold() < 1 || request.threshold() > 10)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The anomaly threshold is a number of standard deviations between 1 and 10");
        }
        if (rule.getType() == RuleType.UPTIME
                && (request.threshold() < 1 || request.threshold() > 10 || request.threshold() % 1 != 0)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "The uptime threshold is a whole number of consecutive failures (1 to 10)");
        }
        if (rule.getType() == RuleType.SLO_BURN && (request.threshold() < 1 || request.threshold() > 1000)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The burn rate threshold is between 1 and 1000");
        }
        rule.update(
                request.threshold(),
                request.windowSeconds(),
                request.minRequests(),
                request.severity(),
                request.enabled());
        if (request.runbook() != null) {
            rule.setRunbook(request.runbook().strip());
        }
        return RuleResponse.from(rule);
    }
}
