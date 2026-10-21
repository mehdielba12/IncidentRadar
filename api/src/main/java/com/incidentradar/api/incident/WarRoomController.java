package com.incidentradar.api.incident;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.incident.WarRoomService.Message;
import com.incidentradar.api.incident.WarRoomService.StatusUpdate;
import com.incidentradar.api.incident.WarRoomService.WarRoom;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The war room of an incident. Everyone in the organization reads it; developers and administrators write. New
 * messages are pushed to the browsers (SSE).
 */
@RestController
@RequestMapping("/api/incidents/{id}/war-room")
public class WarRoomController {

    public record MessageRequest(@NotBlank @Size(max = 2000) String text) {}

    /** {@code null} leaves the role empty. */
    public record RolesRequest(Long commanderId, Long commsId) {}

    public record StatusUpdateRequest(
            @NotNull @Pattern(regexp = "INVESTIGATING|IDENTIFIED|MONITORING|RESOLVED")
            String status,

            @NotBlank @Size(max = 1000) String message) {}

    private final WarRoomService warRooms;

    public WarRoomController(WarRoomService warRooms) {
        this.warRooms = warRooms;
    }

    @GetMapping
    public WarRoom get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return warRooms.get(user, id);
    }

    @PostMapping("/messages")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public Message post(
            @PathVariable long id,
            @Valid @RequestBody MessageRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return warRooms.post(user, id, request.text());
    }

    /** Sets both roles; each change is recorded in the incident history. */
    @PutMapping("/roles")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public WarRoom roles(
            @PathVariable long id, @RequestBody RolesRequest request, @AuthenticationPrincipal AuthenticatedUser user) {
        return warRooms.setRoles(user, id, request.commanderId(), request.commsId());
    }

    @PostMapping("/status-updates")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public StatusUpdate publish(
            @PathVariable long id,
            @Valid @RequestBody StatusUpdateRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return warRooms.publish(user, id, request.status(), request.message());
    }
}
