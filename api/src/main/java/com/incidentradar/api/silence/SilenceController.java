package com.incidentradar.api.silence;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.silence.SilenceService.Silence;
import com.incidentradar.common.incident.RuleType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Silences (maintenance windows). Everyone sees them; developers and administrators create and end them. */
@RestController
@RequestMapping("/api/silences")
public class SilenceController {

    /**
     * @param serviceId null for every service of the organization
     * @param ruleType null for every rule
     * @param startsAt null to start now
     */
    public record SilenceRequest(
            Long serviceId,
            RuleType ruleType,
            Instant startsAt,
            @Min(5) @Max(43_200) int durationMinutes,
            @Size(max = 300) String reason) {}

    private final SilenceService silences;

    public SilenceController(SilenceService silences) {
        this.silences = silences;
    }

    /** Active and upcoming silences, then those of the last 7 days. */
    @GetMapping
    public List<Silence> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return silences.list(user.organizationId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Silence create(@Valid @RequestBody SilenceRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        return silences.create(
                user,
                request.serviceId(),
                request.ruleType(),
                request.startsAt(),
                request.durationMinutes(),
                request.reason());
    }

    /** Ends a silence now (or cancels one that has not started). */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Silence cancel(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return silences.cancel(user.organizationId(), id);
    }
}
