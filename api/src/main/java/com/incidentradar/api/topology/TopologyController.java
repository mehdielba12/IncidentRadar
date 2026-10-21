package com.incidentradar.api.topology;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.metrics.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The service map: calls between services discovered from shared request ids. Every role reads it. */
@RestController
@RequestMapping("/api/topology")
public class TopologyController {

    /** The discovery joins requests on their id; a day keeps that join cheap. */
    static final Duration MAX_PERIOD = Duration.ofDays(1);

    private final TopologyService topology;

    public TopologyController(TopologyService topology) {
        this.topology = topology;
    }

    @GetMapping
    public List<TopologyService.Edge> edges(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var range = TimeRange.of(from, to);
        if (range.duration().compareTo(MAX_PERIOD) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The period cannot exceed 24 hours");
        }
        return topology.edges(user.organizationId(), range);
    }
}
