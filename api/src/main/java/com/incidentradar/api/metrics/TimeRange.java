package com.incidentradar.api.metrics;

import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A validated [from, to) period for read queries. */
public record TimeRange(Instant from, Instant to) {

    static final Duration DEFAULT = Duration.ofHours(1);
    static final Duration MAX = Duration.ofDays(7);

    /** Defaults to the last hour; rejects inverted or overlong ranges. */
    public static TimeRange of(Instant from, Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(DEFAULT);
        if (!start.isBefore(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from must be before to");
        }
        if (Duration.between(start, end).compareTo(MAX) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The period cannot exceed 7 days");
        }
        return new TimeRange(start, end);
    }

    public Duration duration() {
        return Duration.between(from, to);
    }

    /** Bucket size giving about 60 points on a chart, at least one minute. */
    public Duration bucket() {
        long seconds = Math.max(60, duration().toSeconds() / 60);
        long[] steps = {60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600};
        for (long step : steps) {
            if (seconds <= step) {
                return Duration.ofSeconds(step);
            }
        }
        return Duration.ofSeconds(steps[steps.length - 1]);
    }
}
