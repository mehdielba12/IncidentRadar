package com.incidentradar.api.metrics;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.metrics.MetricsDtos.DeploymentResponse;
import com.incidentradar.api.metrics.MetricsDtos.Overview;
import com.incidentradar.api.metrics.MetricsDtos.TimeSeries;
import com.incidentradar.common.service.Environment;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Read-only dashboard data, available to every role. Periods default to the last hour. */
@RestController
@RequestMapping("/api")
public class MetricsController {

    private final MetricsQueryService metrics;

    public MetricsController(MetricsQueryService metrics) {
        this.metrics = metrics;
    }

    @GetMapping("/metrics/overview")
    public Overview overview(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) Environment environment,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return metrics.overview(user.organizationId(), TimeRange.of(from, to), environment);
    }

    @GetMapping("/metrics/timeseries")
    public TimeSeries timeSeries(
            @RequestParam long serviceId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @AuthenticationPrincipal AuthenticatedUser user) {
        if (!metrics.serviceInOrganization(user.organizationId(), serviceId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
        }
        return metrics.timeSeries(serviceId, TimeRange.of(from, to));
    }

    /** Small per-service series for the dashboard cards, in one call. */
    @GetMapping("/metrics/sparklines")
    public List<MetricsQueryService.Sparkline> sparklines(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return metrics.sparklines(user.organizationId(), TimeRange.of(from, to));
    }

    @GetMapping("/deployments")
    public List<DeploymentResponse> deployments(
            @RequestParam(required = false) Long serviceId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return metrics.deployments(user.organizationId(), serviceId, TimeRange.of(from, to));
    }
}
