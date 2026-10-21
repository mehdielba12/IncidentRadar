package com.incidentradar.api.live;

import com.incidentradar.api.auth.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** The live event stream of the signed-in user's organization. */
@RestController
public class LiveController {

    private final LiveEvents events;

    public LiveController(LiveEvents events) {
        this.events = events;
    }

    @Operation(
            summary = "Live events (Server-Sent Events)",
            description =
                    "incident-opened and incident-changed with {id, status, severity}; resync after a reconnection.")
    @GetMapping(path = "/api/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal AuthenticatedUser user) {
        return events.subscribe(user.organizationId());
    }

    /** The keep-alive of the event streams runs on Spring's scheduler. */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {}
}
