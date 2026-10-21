package com.incidentradar.api.uptime;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.uptime.UptimeService.Check;
import com.incidentradar.api.uptime.UptimeService.CheckRequest;
import com.incidentradar.api.uptime.UptimeService.History;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Uptime checks. Everyone in the organization sees them and their history; developers and administrators manage
 * them.
 */
@RestController
@RequestMapping("/api/uptime")
public class UptimeController {

    private final UptimeService uptime;

    public UptimeController(UptimeService uptime) {
        this.uptime = uptime;
    }

    @GetMapping
    public List<Check> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return uptime.list(user.organizationId());
    }

    @GetMapping("/{id}")
    public Check get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return uptime.get(user.organizationId(), id);
    }

    /** Availability and latency per bucket (5 min over 24 h, 1 h over 7 days), and the failures of the period. */
    @GetMapping("/{id}/history")
    public History history(
            @PathVariable long id,
            @RequestParam(defaultValue = "24") @Min(1) @Max(168) int hours,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return uptime.history(user.organizationId(), id, hours);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Check create(@Valid @RequestBody CheckRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        return uptime.create(user.organizationId(), request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Check update(
            @PathVariable long id,
            @Valid @RequestBody CheckRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return uptime.update(user.organizationId(), id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public void delete(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        uptime.delete(user.organizationId(), id);
    }
}
