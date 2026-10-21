package com.incidentradar.api.slo;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Availability objectives per service. Every role reads them; administrators set them. */
@RestController
@RequestMapping("/api/slos")
public class SloController {

    /** 99.999 % at most: beyond, a 28-day budget is a handful of requests. */
    public record SloRequest(
            @DecimalMin("0.5") @DecimalMax("0.99999") double objective,
            @Min(1) @Max(30) int windowDays) {}

    private final SloService slos;

    public SloController(SloService slos) {
        this.slos = slos;
    }

    /** Every active service: its objective (if any), availability, remaining budget and current burn rate. */
    @GetMapping
    public List<SloService.SloStatus> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return slos.list(user.organizationId(), Instant.now());
    }

    /** Remaining error budget over the SLO window, for a chart. */
    @GetMapping("/{serviceId}/budget")
    public List<SloService.BudgetPoint> budget(
            @PathVariable long serviceId, @AuthenticationPrincipal AuthenticatedUser user) {
        requireService(user, serviceId);
        return slos.history(serviceId, Instant.now());
    }

    @PutMapping("/{serviceId}")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(
            @PathVariable long serviceId,
            @Valid @RequestBody SloRequest request,
            @AuthenticationPrincipal AuthenticatedUser admin) {
        requireService(admin, serviceId);
        slos.save(serviceId, request.objective(), request.windowDays());
    }

    @DeleteMapping("/{serviceId}")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long serviceId, @AuthenticationPrincipal AuthenticatedUser admin) {
        requireService(admin, serviceId);
        if (!slos.delete(serviceId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No SLO for this service");
        }
    }

    /** 404 for a service of another organization too. */
    private void requireService(AuthenticatedUser user, long serviceId) {
        if (!slos.serviceExists(user.organizationId(), serviceId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
        }
    }
}
