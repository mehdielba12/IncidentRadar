package com.incidentradar.api.errors;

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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Error groups: the list to triage, one group in detail, and its status (changed by developers and administrators). */
@RestController
@RequestMapping("/api/errors")
@Validated
public class ErrorController {

    public record StatusRequest(
            @NotNull @Pattern(regexp = "UNRESOLVED|RESOLVED|IGNORED")
            String status) {}

    private final ErrorService errors;

    public ErrorController(ErrorService errors) {
        this.errors = errors;
    }

    /**
     * @param sort recent (last seen), frequent (occurrences in 24 h) or new (first seen)
     */
    @GetMapping
    public List<ErrorService.ErrorGroup> list(
            @RequestParam(required = false) Long serviceId,
            @RequestParam(defaultValue = "UNRESOLVED") @Pattern(regexp = "UNRESOLVED|RESOLVED|IGNORED|ALL")
                    String status,
            @RequestParam(defaultValue = "recent") @Pattern(regexp = "recent|frequent|new") String sort,
            @RequestParam(required = false) @Size(max = 200) String q,
            @RequestParam(defaultValue = "100") @Min(1) @Max(200) int limit,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return errors.list(user.organizationId(), serviceId, status, sort, q, limit);
    }

    @GetMapping("/{id}")
    public ErrorService.Detail get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return errors.get(user.organizationId(), id);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public ErrorService.Detail status(
            @PathVariable long id,
            @Valid @RequestBody StatusRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return errors.setStatus(user.organizationId(), id, request.status());
    }
}
