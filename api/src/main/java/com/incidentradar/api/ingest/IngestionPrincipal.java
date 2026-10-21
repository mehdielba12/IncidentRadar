package com.incidentradar.api.ingest;

/** Identity of a request authenticated by an ingestion key: the application of one service. */
public record IngestionPrincipal(long serviceId, String serviceName, String keyPrefix) {}
