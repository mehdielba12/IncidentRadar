package com.incidentradar.api.service;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.service.ServiceDtos.CreateServiceRequest;
import com.incidentradar.api.service.ServiceDtos.CreatedKeyResponse;
import com.incidentradar.api.service.ServiceDtos.KeyResponse;
import com.incidentradar.api.service.ServiceDtos.ServiceResponse;
import com.incidentradar.api.service.ServiceDtos.UpdateServiceRequest;
import com.incidentradar.common.service.Environment;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/services")
public class ServiceController {

    private final MonitoredServiceService serviceService;

    public ServiceController(MonitoredServiceService serviceService) {
        this.serviceService = serviceService;
    }

    /** Readable by every role: the dashboard filters need the list of services. */
    @GetMapping
    public List<ServiceResponse> list(
            @RequestParam(required = false) Environment environment, @AuthenticationPrincipal AuthenticatedUser user) {
        return serviceService.list(user.organizationId(), environment);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public ServiceResponse create(
            @Valid @RequestBody CreateServiceRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return serviceService.create(admin.organizationId(), request);
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ServiceResponse update(
            @PathVariable long id,
            @Valid @RequestBody UpdateServiceRequest request,
            @AuthenticationPrincipal AuthenticatedUser admin) {
        return serviceService.update(admin.organizationId(), id, request);
    }

    @GetMapping("/{id}/keys")
    @PreAuthorize("hasRole('ADMIN')")
    public List<KeyResponse> listKeys(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser admin) {
        return serviceService.listKeys(admin.organizationId(), id);
    }

    @PostMapping("/{id}/keys")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public CreatedKeyResponse createKey(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser admin) {
        return serviceService.createKey(admin.organizationId(), id);
    }

    @PostMapping("/{id}/keys/{keyId}/revoke")
    @PreAuthorize("hasRole('ADMIN')")
    public KeyResponse revokeKey(
            @PathVariable long id, @PathVariable long keyId, @AuthenticationPrincipal AuthenticatedUser admin) {
        return serviceService.revokeKey(admin.organizationId(), id, keyId);
    }
}
