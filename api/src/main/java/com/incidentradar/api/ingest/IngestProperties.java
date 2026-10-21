package com.incidentradar.api.ingest;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Limits applied to the ingestion endpoint.
 *
 * @param maxBatchEvents    events per batch
 * @param maxBodyBytes      size of a batch request body
 * @param requestsPerSecond sustained batches per second, per ingestion key
 * @param burst             batches a key may send at once before being throttled
 */
@Validated
@ConfigurationProperties("incidentradar.ingest")
public record IngestProperties(
        @DefaultValue("500") @Positive int maxBatchEvents,
        @DefaultValue("1048576") @Positive long maxBodyBytes,
        @DefaultValue("20") @Positive double requestsPerSecond,
        @DefaultValue("40") @Positive int burst) {}
