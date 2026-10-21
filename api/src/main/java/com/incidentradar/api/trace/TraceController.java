package com.incidentradar.api.trace;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.metrics.TimeRange;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Traces: the slowest or latest of a period (24 hours at most), and one trace as a waterfall with its logs. */
@RestController
@RequestMapping("/api/traces")
@Validated
public class TraceController {

    static final Duration MAX_PERIOD = Duration.ofDays(1);

    private final TraceService traces;

    public TraceController(TraceService traces) {
        this.traces = traces;
    }

    /** The slowest (or most recent) traces of the period, optionally for one service or with failures only. */
    @GetMapping
    public List<TraceService.TraceSummary> list(
            @RequestParam(required = false) Long serviceId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean errorsOnly,
            @RequestParam(defaultValue = "0") @Min(0) @Max(3_600_000) long minDurationMs,
            @RequestParam(defaultValue = "slowest") @Pattern(regexp = "slowest|recent") String sort,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var range = TimeRange.of(from, to);
        if (range.duration().compareTo(MAX_PERIOD) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The period cannot exceed 24 hours");
        }
        return traces.list(user.organizationId(), serviceId, range, errorsOnly, minDurationMs, sort);
    }

    @GetMapping("/{requestId}")
    public TraceService.Trace get(@PathVariable String requestId, @AuthenticationPrincipal AuthenticatedUser user) {
        return traces.get(user.organizationId(), requestId);
    }
}
