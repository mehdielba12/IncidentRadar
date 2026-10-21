package com.incidentradar.api.business;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Business metrics: the list, one metric over 24 hours or 7 days, and how a metric is named and aggregated. */
@RestController
@RequestMapping("/api/business-metrics")
@Validated
public class BusinessMetricController {

    public record Definition(
            @Size(max = 100) String label,
            @Size(max = 20) String unit,
            @NotNull @Pattern(regexp = "SUM|AVG") String aggregation) {}

    private final BusinessMetricService metrics;

    public BusinessMetricController(BusinessMetricService metrics) {
        this.metrics = metrics;
    }

    /** Metrics seen in the last 7 days. */
    @GetMapping
    public List<BusinessMetricService.Metric> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return metrics.list(user.organizationId());
    }

    @GetMapping("/{serviceId}/{name}")
    public BusinessMetricService.Series series(
            @PathVariable long serviceId,
            @PathVariable String name,
            @RequestParam(defaultValue = "24") @Min(1) @Max(168) int hours,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return metrics.series(user.organizationId(), serviceId, name, hours);
    }

    @PutMapping("/{serviceId}/{name}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Definition define(
            @PathVariable long serviceId,
            @PathVariable String name,
            @Valid @RequestBody Definition definition,
            @AuthenticationPrincipal AuthenticatedUser user) {
        metrics.define(
                user.organizationId(),
                serviceId,
                name,
                definition.label(),
                definition.unit(),
                definition.aggregation());
        return definition;
    }
}
