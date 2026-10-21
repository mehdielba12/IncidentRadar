package com.incidentradar.api.rule;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.rule.RuleController.RuleResponse;
import com.incidentradar.common.incident.AlertRuleRepository;
import com.incidentradar.common.incident.CustomKind;
import com.incidentradar.common.incident.Severity;
import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The organization's own rules (type CUSTOM): created, changed and deleted by its administrators. They are listed
 * with the built-in rules by {@code GET /api/rules}.
 */
@RestController
@RequestMapping("/api/rules/custom")
@PreAuthorize("hasRole('ADMIN')")
public class CustomRuleController {

    /**
     * @param pattern  LOG_PATTERN: text the log contains; ROUTE_*: the route (e.g. {@code /api/orders/{id}});
     *                 NEW_ERROR: optional text of the error title
     * @param logLevel LOG_PATTERN only: WARN (warnings and errors), ERROR, or null for every level
     */
    public record CustomRuleRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull CustomKind kind,
            Long serviceId,
            @Size(max = 200) String pattern,
            @Pattern(regexp = "WARN|ERROR") String logLevel,
            @Positive double threshold,
            @Min(30) @Max(3600) int windowSeconds,
            @Min(1) @Max(100_000) int minRequests,
            @NotNull Severity severity,
            boolean enabled,
            @Size(max = 4000) String runbook) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final AlertRuleRepository rules;
    private final EntityManager entities;

    public CustomRuleController(NamedParameterJdbcTemplate jdbc, AlertRuleRepository rules, EntityManager entities) {
        this.jdbc = jdbc;
        this.rules = rules;
        this.entities = entities;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public RuleResponse create(
            @Valid @RequestBody CustomRuleRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        var params = validated(request, admin).addValue("kind", request.kind().name());
        long id;
        try {
            id = jdbc.queryForObject("""
                    INSERT INTO alert_rules (organization_id, type, custom_kind, name, service_id, pattern, log_level, threshold,
                                             window_seconds, min_requests, severity, enabled, runbook)
                    VALUES (:org, 'CUSTOM', :kind, :name, :service, :pattern, :level, :threshold, :window, :minRequests,
                            :severity, :enabled, :runbook)
                    RETURNING id
                    """, params, Long.class);
        } catch (DuplicateKeyException e) {
            throw nameTaken();
        }
        return find(id, admin);
    }

    /** The kind of a rule does not change: delete it and create another. */
    @PutMapping("/{id}")
    @Transactional
    public RuleResponse update(
            @PathVariable long id,
            @Valid @RequestBody CustomRuleRequest request,
            @AuthenticationPrincipal AuthenticatedUser admin) {
        var existing = rules.findByIdAndOrganizationId(id, admin.organizationId())
                .filter(r -> r.getCustomKind() != null && !r.isArchived())
                .orElseThrow(CustomRuleController::notFound);
        if (existing.getCustomKind() != request.kind()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The kind of a rule cannot change");
        }
        try {
            jdbc.update("""
                    UPDATE alert_rules SET name = :name, service_id = :service, pattern = :pattern, log_level = :level,
                           threshold = :threshold, window_seconds = :window, min_requests = :minRequests,
                           severity = :severity, enabled = :enabled, runbook = :runbook, updated_at = now()
                    WHERE id = :id AND organization_id = :org
                    """, validated(request, admin).addValue("id", id));
        } catch (DuplicateKeyException e) {
            throw nameTaken();
        }
        // Updated with SQL: the entity loaded above is stale.
        entities.refresh(existing);
        return RuleResponse.from(existing);
    }

    /** Deletes the rule, or archives it (disabled, hidden) when incidents refer to it. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void delete(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser admin) {
        rules.findByIdAndOrganizationId(id, admin.organizationId())
                .filter(r -> r.getCustomKind() != null && !r.isArchived())
                .orElseThrow(CustomRuleController::notFound);
        var params = new MapSqlParameterSource("id", id);
        boolean used = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM incidents WHERE rule_id = :id)", params, Boolean.class));
        if (used) {
            jdbc.update(
                    "UPDATE alert_rules SET archived = TRUE, enabled = FALSE, updated_at = now() WHERE id = :id",
                    params);
        } else {
            jdbc.update("DELETE FROM alert_rules WHERE id = :id", params);
        }
    }

    private MapSqlParameterSource validated(CustomRuleRequest r, AuthenticatedUser admin) {
        String pattern = r.pattern() == null ? "" : r.pattern().strip();
        switch (r.kind()) {
            case LOG_PATTERN -> {
                require(!pattern.isEmpty(), "The text to look for in the logs is required");
                require(
                        r.threshold() >= 1 && r.threshold() <= 100_000 && r.threshold() % 1 == 0,
                        "The threshold is a whole number of logs (1 to 100000)");
            }
            case ROUTE_LATENCY -> {
                require(pattern.startsWith("/"), "The route starts with / (e.g. /api/orders/{id})");
                require(r.threshold() <= 600_000, "The latency threshold is at most 600000 ms");
            }
            case ROUTE_ERROR_RATE -> {
                require(pattern.startsWith("/"), "The route starts with / (e.g. /api/orders/{id})");
                require(r.threshold() < 1, "The error rate threshold is a ratio below 1");
            }
            case METRIC_BELOW, METRIC_ABOVE, METRIC_DROP -> {
                require(
                        pattern.matches("^[a-z][a-z0-9_.]{0,63}$"),
                        "The metric name is required: lowercase letters, digits, _ or ., starting with a letter");
                require(
                        r.kind() != CustomKind.METRIC_DROP || r.threshold() < 1,
                        "The drop threshold is a ratio below 1 (e.g. 0.5 for 50 %)");
            }
            case NEW_ERROR ->
                require(
                        r.threshold() >= 1 && r.threshold() <= 100_000 && r.threshold() % 1 == 0,
                        "The threshold is a whole number of occurrences (1 to 100000)");
        }
        require(r.logLevel() == null || r.kind() == CustomKind.LOG_PATTERN, "A log level only applies to log rules");
        if (r.serviceId() != null) {
            boolean ours = !jdbc.queryForList(
                            "SELECT id FROM services WHERE id = :id AND organization_id = :org",
                            new MapSqlParameterSource("id", r.serviceId()).addValue("org", admin.organizationId()),
                            Long.class)
                    .isEmpty();
            if (!ours) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
            }
        }
        // ROUTE_*: minimum requests; METRIC_DROP: minimum value the day before.
        boolean requests = r.kind() == CustomKind.ROUTE_LATENCY
                || r.kind() == CustomKind.ROUTE_ERROR_RATE
                || r.kind() == CustomKind.METRIC_DROP;
        return new MapSqlParameterSource()
                .addValue("org", admin.organizationId())
                .addValue("name", r.name().strip())
                .addValue("service", r.serviceId())
                .addValue("pattern", pattern)
                .addValue("level", r.logLevel())
                .addValue("threshold", r.threshold())
                .addValue("window", r.windowSeconds())
                .addValue("minRequests", requests ? r.minRequests() : 1)
                .addValue("severity", r.severity().name())
                .addValue("enabled", r.enabled())
                .addValue("runbook", r.runbook() == null ? "" : r.runbook().strip());
    }

    private RuleResponse find(long id, AuthenticatedUser admin) {
        return rules.findByIdAndOrganizationId(id, admin.organizationId())
                .map(RuleResponse::from)
                .orElseThrow(CustomRuleController::notFound);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Custom rule not found");
    }

    private static ResponseStatusException nameTaken() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "A custom rule with this name already exists");
    }
}
