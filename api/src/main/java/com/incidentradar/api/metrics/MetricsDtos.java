package com.incidentradar.api.metrics;

import com.incidentradar.common.service.Environment;
import java.time.Instant;
import java.util.List;

public final class MetricsDtos {

    private MetricsDtos() {}

    /**
     * Summary of one service over the period. Ratios and percentiles are null when there was no
     * request: the UI must then show "no data" rather than a healthy 0 %.
     *
     * @param errorRate share of responses with a 5xx status, between 0 and 1
     * @param p95Ms     duration below which 95 % of the requests of the period completed
     * @param openIncidents unresolved incidents of the service, whatever the period
     */
    public record ServiceOverview(
            long serviceId,
            String name,
            Environment environment,
            boolean active,
            long requestCount,
            long errorCount,
            Double errorRate,
            Double p95Ms,
            Instant lastHeartbeat,
            long openIncidents) {}

    public record Overview(Instant from, Instant to, List<ServiceOverview> services) {}

    /** One chart point. {@code errorRate} and {@code p95Ms} are null for buckets without requests. */
    public record Bucket(Instant time, long requests, long errors, Double errorRate, Double p95Ms) {}

    public record TimeSeries(long serviceId, Instant from, Instant to, long bucketSeconds, List<Bucket> buckets) {}

    public record DeploymentResponse(
            long id, long serviceId, String serviceName, Instant timestamp, String version, String description) {}
}
