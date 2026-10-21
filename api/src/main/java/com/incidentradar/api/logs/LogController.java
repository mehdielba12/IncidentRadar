package com.incidentradar.api.logs;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.logs.LogDtos.LogEntry;
import com.incidentradar.api.logs.LogDtos.LogPage;
import com.incidentradar.api.logs.LogQueryService.Criteria;
import com.incidentradar.api.metrics.TimeRange;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/logs")
public class LogController {

    private final LogQueryService logs;

    public LogController(LogQueryService logs) {
        this.logs = logs;
    }

    @GetMapping
    public LogPage search(
            @RequestParam(required = false) Long serviceId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) @Pattern(regexp = "(?i)TRACE|DEBUG|INFO|WARN|ERROR") String level,
            @RequestParam(required = false) @Size(max = 200) String q,
            @RequestParam(required = false) @Size(max = 100) String requestId,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var criteria = new Criteria(
                user.organizationId(),
                serviceId,
                TimeRange.of(from, to),
                blankToNull(level),
                blankToNull(q),
                blankToNull(requestId));
        return logs.search(criteria, page, size);
    }

    /** Volume of the matching logs per time bucket and level (the level filter is not applied). */
    @GetMapping("/histogram")
    public LogQueryService.Histogram histogram(
            @RequestParam(required = false) Long serviceId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) @Size(max = 200) String q,
            @RequestParam(required = false) @Size(max = 100) String requestId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return logs.histogram(new Criteria(
                user.organizationId(),
                serviceId,
                TimeRange.of(from, to),
                null,
                blankToNull(q),
                blankToNull(requestId)));
    }

    @GetMapping("/{id}")
    public LogEntry get(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return logs.find(user.organizationId(), id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Log not found"));
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }
}
