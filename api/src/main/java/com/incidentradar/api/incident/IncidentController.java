package com.incidentradar.api.incident;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.incident.IncidentCommandService.TargetStatus;
import com.incidentradar.api.incident.IncidentDtos.IncidentDetail;
import com.incidentradar.api.incident.IncidentDtos.IncidentSummary;
import com.incidentradar.api.incident.IncidentDtos.OpenCount;
import com.incidentradar.api.incident.TimelineService.Timeline;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Incidents opened by the worker. Every role reads them; developers and administrators act on them. */
@RestController
@RequestMapping("/api/incidents")
public class IncidentController {

    public record AssignRequest(Long assigneeId) {}

    public record CommentRequest(@NotBlank @Size(max = 2000) String text) {}

    public record StatusRequest(
            @NotNull TargetStatus status, @Size(max = 2000) String comment) {}

    public record Assignee(long id, String fullName, String role) {}

    /** A runbook step checked or unchecked; {@code step} is its line index in the rule's runbook. */
    public record RunbookStepRequest(@Min(0) @Max(99) int step, boolean done) {}

    private final IncidentQueryService incidents;
    private final IncidentCommandService commands;
    private final TimelineService timelines;
    private final CorrelationService correlations;
    private final ReplayService replays;
    private final ImpactService impacts;
    private final NamedParameterJdbcTemplate jdbc;
    private final IncidentStatsService stats;

    public IncidentController(
            IncidentQueryService incidents,
            IncidentCommandService commands,
            TimelineService timelines,
            CorrelationService correlations,
            ReplayService replays,
            ImpactService impacts,
            NamedParameterJdbcTemplate jdbc,
            IncidentStatsService stats) {
        this.incidents = incidents;
        this.commands = commands;
        this.timelines = timelines;
        this.correlations = correlations;
        this.replays = replays;
        this.impacts = impacts;
        this.jdbc = jdbc;
        this.stats = stats;
    }

    @GetMapping
    public List<IncidentSummary> list(
            @RequestParam(required = false) Boolean open,
            @RequestParam(required = false) Long serviceId,
            @RequestParam(defaultValue = "100") @Min(1) @Max(500) int limit,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return incidents.list(user.organizationId(), open, serviceId, limit);
    }

    /** Incidents per day and severity, time to take charge and to resolve, top services and rules. */
    @GetMapping("/stats")
    public IncidentStatsService.Stats stats(
            @RequestParam(defaultValue = "30") @Min(7) @Max(90) int days,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return stats.stats(user.organizationId(), days, Instant.now());
    }

    /** Polled by the UI to notify users of open incidents. */
    @GetMapping("/open-count")
    public OpenCount openCount(@AuthenticationPrincipal AuthenticatedUser user) {
        return incidents.openCount(user.organizationId());
    }

    /** People an incident can be assigned to. */
    @GetMapping("/assignees")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public List<Assignee> assignees(@AuthenticationPrincipal AuthenticatedUser user) {
        return jdbc.query(
                """
                SELECT id, full_name, role FROM users
                WHERE active AND role IN ('DEVELOPER', 'ADMIN') AND organization_id = :organizationId
                ORDER BY full_name
                """,
                new MapSqlParameterSource("organizationId", user.organizationId()),
                (rs, n) -> new Assignee(rs.getLong(1), rs.getString(2), rs.getString(3)));
    }

    /** Incidents probably linked to this one: same service, or errors on the same requests, at the same time. */
    @GetMapping("/{id}/related")
    public List<CorrelationService.RelatedIncident> related(
            @PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user); // 404 if unknown
        return correlations.related(id);
    }

    /** Groups of related open incidents, with their probable origin, for the incident list. */
    @GetMapping("/groups")
    public List<CorrelationService.Group> groups(@AuthenticationPrincipal AuthenticatedUser user) {
        var open = incidents.list(user.organizationId(), true, null, 100).stream()
                .map(IncidentSummary::id)
                .toList();
        return correlations.groups(open);
    }

    @GetMapping("/{id}")
    public IncidentDetail get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return incidents.find(user.organizationId(), id).orElseThrow(IncidentController::notFound);
    }

    /** Evidence for the investigation: deployments, metrics, error logs and history around the incident. */
    @GetMapping("/{id}/timeline")
    public Timeline timeline(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return timelines.build(user.organizationId(), id, Instant.now()).orElseThrow(IncidentController::notFound);
    }

    /** Every service, minute by minute, around the incident: replayed on the service map. */
    @GetMapping("/{id}/replay")
    public ReplayService.Replay replay(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user);
        return replays.build(id, Instant.now()).orElseThrow(IncidentController::notFound);
    }

    /** What the incident cost: duration, and failed requests on its service and the correlated ones. */
    @GetMapping("/{id}/impact")
    public ImpactService.Impact impact(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user);
        return impacts.measure(id, Instant.now()).orElseThrow(IncidentController::notFound);
    }

    @PostMapping("/{id}/assign")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public IncidentDetail assign(
            @PathVariable long id,
            @RequestBody AssignRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user);
        commands.assign(id, request.assigneeId(), user.id());
        return get(id, user);
    }

    @PostMapping("/{id}/comments")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public IncidentDetail comment(
            @PathVariable long id,
            @Valid @RequestBody CommentRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user);
        commands.comment(id, request.text(), user.id());
        return get(id, user);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public IncidentDetail changeStatus(
            @PathVariable long id,
            @Valid @RequestBody StatusRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user);
        commands.changeStatus(id, request.status(), request.comment(), user.id());
        return get(id, user);
    }

    /** Checks or unchecks a step of the rule's runbook; the history keeps who did what. */
    @PostMapping("/{id}/runbook")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public IncidentDetail runbookStep(
            @PathVariable long id,
            @Valid @RequestBody RunbookStepRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        get(id, user);
        commands.runbookStep(id, request.step(), request.done(), user.id());
        return get(id, user);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found");
    }
}
