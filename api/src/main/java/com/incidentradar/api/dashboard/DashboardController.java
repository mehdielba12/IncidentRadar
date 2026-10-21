package com.incidentradar.api.dashboard;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.dashboard.DashboardService.Dashboard;
import com.incidentradar.api.dashboard.DashboardService.Summary;
import com.incidentradar.api.dashboard.DashboardService.Widget;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Custom dashboards, shared by the organization: everyone reads them, developers and administrators compose them. */
@RestController
@RequestMapping("/api/dashboards")
public class DashboardController {

    public record DashboardRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @Size(max = 24) List<@Valid @NotNull Widget> widgets) {}

    private final DashboardService dashboards;

    public DashboardController(DashboardService dashboards) {
        this.dashboards = dashboards;
    }

    @GetMapping
    public List<Summary> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return dashboards.list(user.organizationId());
    }

    @GetMapping("/{id}")
    public Dashboard get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return dashboards.get(user.organizationId(), id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Dashboard create(
            @Valid @RequestBody DashboardRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        return dashboards.create(user, request.name(), request.widgets());
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Dashboard update(
            @PathVariable long id,
            @Valid @RequestBody DashboardRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return dashboards.update(user, id, request.name(), request.widgets());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public void delete(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        dashboards.delete(user.organizationId(), id);
    }
}
