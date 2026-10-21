package com.incidentradar.worker.retention;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes raw logs, request metrics and heartbeats older than the retention period (7 days),
 * in small batches to avoid long locks, and per-minute rollups older than 35 days. Deployments,
 * incidents and their history are kept.
 */
@Component
public class RetentionJob {

    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);
    private static final String[] TABLES = {"log_events", "request_metrics", "heartbeats"};
    private static final int BATCH = 10_000;
    /** Per-minute rollups: enough for 28-day SLO windows, with a margin. */
    static final Duration ROLLUP_RETENTION = Duration.ofDays(35);

    private final JdbcTemplate jdbc;
    private final Duration retention;

    public RetentionJob(JdbcTemplate jdbc, @Value("${incidentradar.worker.retention:7d}") Duration retention) {
        this.jdbc = jdbc;
        this.retention = retention;
    }

    @Scheduled(cron = "${incidentradar.worker.retention-cron:0 30 3 * * *}")
    public void run() {
        purge(Instant.now());
    }

    /** Returns the number of rows deleted. */
    public long purge(Instant now) {
        var cutoff = Timestamp.from(now.minus(retention));
        long total = 0;
        for (String table : TABLES) {
            int deleted;
            do {
                // Table names come from the constant above, never from input.
                deleted = jdbc.update(
                        "DELETE FROM " + table + " WHERE id IN (SELECT id FROM " + table + " WHERE ts < ? LIMIT ?)",
                        cutoff,
                        BATCH);
                total += deleted;
            } while (deleted == BATCH);
        }
        total += jdbc.update(
                "DELETE FROM request_minutes WHERE minute < ?", Timestamp.from(now.minus(ROLLUP_RETENTION)));
        total += jdbc.update("DELETE FROM service_calls WHERE minute < ?", Timestamp.from(now.minus(ROLLUP_RETENTION)));
        total += jdbc.update("DELETE FROM uptime_results WHERE ts < ?", Timestamp.from(now.minus(ROLLUP_RETENTION)));
        // Business metrics are kept like rollups (35 days), for comparisons with the days and weeks before.
        total += jdbc.update("DELETE FROM metric_points WHERE ts < ?", Timestamp.from(now.minus(ROLLUP_RETENTION)));
        total += jdbc.update(
                "DELETE FROM audit_log WHERE created_at < ?", Timestamp.from(now.minus(Duration.ofDays(365))));
        // Housekeeping: delivered notifications after 30 days, rate-limit buckets idle for a day.
        total += jdbc.update(
                "DELETE FROM notification_outbox WHERE sent_at < ?", Timestamp.from(now.minus(Duration.ofDays(30))));
        total += jdbc.update(
                "DELETE FROM rate_limit_buckets WHERE updated_at < ?", Timestamp.from(now.minus(Duration.ofDays(1))));
        log.info("Retention: deleted {} rows older than {}", total, cutoff);
        return total;
    }
}
