package com.incidentradar.api.ingest;

import com.incidentradar.api.config.OpenApiConfig;
import com.incidentradar.api.ingest.IngestDtos.IngestBatch;
import com.incidentradar.api.ingest.IngestDtos.IngestResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ingest")
public class IngestController {

    private final IngestService ingestService;
    private final IngestProperties properties;
    private final MeterRegistry meters;

    public IngestController(IngestService ingestService, IngestProperties properties, MeterRegistry meters) {
        this.ingestService = ingestService;
        this.properties = properties;
        this.meters = meters;
    }

    /** Stores a batch of events for the service that owns the ingestion key. */
    @Operation(
            summary = "Send a batch of events (up to 500)",
            description = "Idempotent: events already received (same eventId) are counted as duplicates. Invalid"
                    + " events are rejected one by one; the others are stored.",
            security = @SecurityRequirement(name = OpenApiConfig.INGESTION_KEY))
    @PostMapping("/batch")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public IngestResult batch(@AuthenticationPrincipal IngestionPrincipal principal, @RequestBody IngestBatch batch) {
        if (batch.events() == null || batch.events().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "events must not be empty");
        }
        if (batch.events().size() > properties.maxBatchEvents()) {
            throw new ResponseStatusException(
                    HttpStatus.CONTENT_TOO_LARGE, "A batch holds at most " + properties.maxBatchEvents() + " events");
        }
        var sample = Timer.start(meters);
        var result = ingestService.ingest(principal.serviceId(), batch.events());
        sample.stop(meters.timer("incidentradar.ingest.batch", "service", principal.serviceName()));
        count(principal, "accepted", result.accepted());
        count(principal, "duplicate", result.duplicates());
        count(principal, "rejected", result.rejected().size());
        return result;
    }

    /** Events received, by service and outcome; exported as incidentradar_ingest_events_total. */
    private void count(IngestionPrincipal principal, String outcome, int amount) {
        if (amount > 0) {
            Counter.builder("incidentradar.ingest.events")
                    .tag("service", principal.serviceName())
                    .tag("outcome", outcome)
                    .register(meters)
                    .increment(amount);
        }
    }
}
