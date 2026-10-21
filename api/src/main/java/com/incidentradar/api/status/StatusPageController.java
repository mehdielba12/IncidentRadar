package com.incidentradar.api.status;

import com.incidentradar.api.ratelimit.RateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The public status page: no sign-in, limited per address, cached briefly by shared caches. */
@RestController
public class StatusPageController {

    static final RateLimiter.Limit PER_ADDRESS = new RateLimiter.Limit(60, Duration.ofMinutes(1));

    private final StatusPageService pages;
    private final RateLimiter limiter;

    public StatusPageController(StatusPageService pages, RateLimiter limiter) {
        this.pages = pages;
        this.limiter = limiter;
    }

    @Operation(
            summary = "Public status page of an organization (404 unless it is enabled)",
            security = {})
    @GetMapping("/api/status/{slug}")
    public ResponseEntity<StatusPageService.StatusPage> page(@PathVariable String slug, HttpServletRequest http) {
        if (!limiter.tryAcquire("status:addr:" + http.getRemoteAddr(), PER_ADDRESS)
                .allowed()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests");
        }
        var page = pages.forSlug(slug).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        // Shared caches may keep it a little: a status page is read by many, all at once during an outage.
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(30)).cachePublic())
                .body(page);
    }
}
