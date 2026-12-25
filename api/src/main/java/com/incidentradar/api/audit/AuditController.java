package com.incidentradar.api.audit;

import com.incidentradar.api.audit.AuditService.Filter;
import com.incidentradar.api.audit.AuditService.Page;
import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The organization's audit log, for its administrators: newest first, filtered by person, resource and period. */
@RestController
@RequestMapping("/api/audit")
@PreAuthorize("hasRole('ADMIN')")
@Validated
public class AuditController {

    private final AuditService audit;

    public AuditController(AuditService audit) {
        this.audit = audit;
    }

    /**
     * @param actor "USER:12" or "API_KEY:3"
     * @param resource first segment of the route after /api ("rules", "services"…)
     */
    @GetMapping
    public Page list(
            @RequestParam(required = false) @Size(max = 40) String actor,
            @RequestParam(required = false) @Size(max = 40) String resource,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return audit.search(user.organizationId(), new Filter(actor, resource, from, to), page, size);
    }
}
