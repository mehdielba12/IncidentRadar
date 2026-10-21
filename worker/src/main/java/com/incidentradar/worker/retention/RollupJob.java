package com.incidentradar.worker.retention;

import com.incidentradar.common.metrics.LatencyHistogram;
import com.incidentradar.common.metrics.ServiceCalls;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Rolls raw request metrics up per service and minute, kept 35 days while raw events are kept 7:
 *
 * <ul>
 *   <li>{@code request_minutes}: requests, errors, p95 and a latency histogram ({@link LatencyHistogram}),
 *       so dashboards over hours or days and 28-day SLOs never read millions of raw rows;
 *   <li>{@code service_calls}: the calls between services, found from the request ids two services both
 *       measured, so the service map and the replay read a few rows per minute.
 * </ul>
 *
 * <p>Each run recomputes the minutes since the last one minus a margin, so events arriving a few minutes
 * late (client retries) are counted, and a worker that was stopped catches up on its own. Both tables are
 * written in one transaction and the recomputation is idempotent: two workers or a repeated run give the
 * same rows.
 */
@Component
public class RollupJob {

    private static final Logger log = LoggerFactory.getLogger(RollupJob.class);

    /** Late events older than this after their minute closed are not rolled up. */
    static final Duration LATE_MARGIN = Duration.ofMinutes(10);
    /** On a first run, everything still in raw storage. */
    static final Duration BACKFILL = Duration.ofDays(7);
    /** At most this much raw data per transaction. */
    static final Duration CHUNK = Duration.ofHours(6);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public RollupJob(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    @Scheduled(initialDelayString = "15s", fixedDelayString = "60s")
    public void run() {
        try {
            rollUp(Instant.now());
        } catch (RuntimeException e) {
            log.error("Rollup failed", e);
        }
    }

    /**
     * Rolls up the closed minutes up to {@code now}, then the older minutes rolled up before histograms and
     * calls existed (an upgrade); returns the service-minutes written. Long catch-ups (first run, long stop,
     * upgrade) go {@link #CHUNK} by {@link #CHUNK}, each in its own transaction: none holds millions of rows,
     * and meanwhile the API reads raw requests for whatever is not rolled up yet.
     */
    public int rollUp(Instant now) {
        Instant end = now.truncatedTo(ChronoUnit.MINUTES); // the current minute is still open
        Timestamp last = jdbc.queryForObject("SELECT max(minute) FROM request_minutes", Timestamp.class);
        Instant start = last == null ? end.minus(BACKFILL) : last.toInstant().minus(LATE_MARGIN);
        int rows = 0;
        for (Instant from = start; from.isBefore(end); from = from.plus(CHUNK)) {
            rows += rollUp(from, min(end, from.plus(CHUNK)));
        }
        Timestamp missing;
        while ((missing = jdbc.queryForObject(
                        "SELECT min(minute) FROM request_minutes WHERE latency_buckets IS NULL"
                                + " AND minute >= ? AND minute < ?",
                        Timestamp.class,
                        Timestamp.from(end.minus(BACKFILL)),
                        Timestamp.from(start)))
                != null) {
            Instant from = missing.toInstant();
            rows += rollUp(from, min(start, from.plus(CHUNK)));
        }
        return rows;
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private int rollUp(Instant start, Instant end) {
        if (!start.isBefore(end)) {
            return 0;
        }
        long began = System.nanoTime();
        Integer rows = transaction.execute(status -> {
            int minutes = jdbc.update(
                    """
                    INSERT INTO request_minutes (service_id, minute, requests, errors, p95_ms, latency_buckets)
                    SELECT service_id, date_trunc('minute', ts), count(*), count(*) FILTER (WHERE http_status >= 500),
                           percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms), %s
                    FROM request_metrics
                    WHERE ts >= ? AND ts < ?
                    GROUP BY 1, 2
                    ON CONFLICT (service_id, minute) DO UPDATE
                        SET requests = EXCLUDED.requests, errors = EXCLUDED.errors, p95_ms = EXCLUDED.p95_ms,
                            latency_buckets = EXCLUDED.latency_buckets
                    """.formatted(LatencyHistogram.sqlArray("duration_ms")),
                    Timestamp.from(start),
                    Timestamp.from(end));
            // Minutes rolled up by an older version whose raw requests are gone: no histogram can be built,
            // mark them done (an empty histogram adds nothing) so the catch-up loop moves on.
            jdbc.update(
                    "UPDATE request_minutes SET latency_buckets = '{}' WHERE latency_buckets IS NULL"
                            + " AND minute >= ? AND minute < ?",
                    Timestamp.from(start),
                    Timestamp.from(end));
            jdbc.update(
                    "DELETE FROM service_calls WHERE minute >= ? AND minute < ?",
                    Timestamp.from(start),
                    Timestamp.from(end));
            jdbc.update(
                    """
                    INSERT INTO service_calls (caller_id, callee_id, minute, calls, failed)
                    SELECT caller, callee, date_trunc('minute', ts), count(*), count(*) FILTER (WHERE http_status >= 500)
                    FROM (%s) calls
                    GROUP BY 1, 2, 3
                    """.formatted(ServiceCalls.SQL),
                    Timestamp.from(start),
                    Timestamp.from(end.plus(ServiceCalls.CALLER_SLACK)),
                    Timestamp.from(start),
                    Timestamp.from(end));
            return minutes;
        });
        long millis = (System.nanoTime() - began) / 1_000_000;
        if (Duration.between(start, end).compareTo(LATE_MARGIN.plusMinutes(5)) > 0) { // a catch-up chunk
            log.info("Rolled up {} service-minutes from {} to {} in {} ms", rows, start, end, millis);
        } else {
            log.debug("Rolled up {} service-minutes from {} to {} in {} ms", rows, start, end, millis);
        }
        return rows == null ? 0 : rows;
    }
}
