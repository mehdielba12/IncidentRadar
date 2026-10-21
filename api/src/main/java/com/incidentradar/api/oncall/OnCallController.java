package com.incidentradar.api.oncall;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The on-call rotation and escalation policy. Everyone sees who is on call; administrators set the rotation. */
@RestController
@RequestMapping("/api/oncall")
public class OnCallController {

    /** {@code memberIds} in rotation order: developers and administrators of the organization. */
    public record OnCallRequest(
            @Min(1) @Max(28) int rotationDays,
            @NotNull Instant anchor,
            boolean escalationEnabled,
            @Min(1) @Max(240) int escalationMinutes,
            @NotNull @Size(max = 50) List<Long> memberIds) {}

    private final OnCallService onCall;

    public OnCallController(OnCallService onCall) {
        this.onCall = onCall;
    }

    @GetMapping
    public OnCallService.OnCall get(@AuthenticationPrincipal AuthenticatedUser user) {
        return onCall.get(user.organizationId());
    }

    @PutMapping
    @PreAuthorize("hasRole('ADMIN')")
    public OnCallService.OnCall update(
            @Valid @RequestBody OnCallRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return onCall.update(
                admin.organizationId(),
                request.rotationDays(),
                request.anchor(),
                request.escalationEnabled(),
                request.escalationMinutes(),
                request.memberIds());
    }
}
