package com.incidentradar.worker.errors;

import java.sql.Array;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Groups the new ERROR logs into error groups (see {@link Fingerprints}): counts, first and last time seen, the
 * version deployed at those times. An error marked fixed that happens again is reopened as a regression. Logs are
 * read in id order from a stored cursor, in one transaction with the groups they update, so each is counted once.
 */
@Component
public class ErrorGroupingJob {

    private static final Logger log = LoggerFactory.getLogger(ErrorGroupingJob.class);
    private static final long LOCK_ID = 7_314_003L;
    static final int BATCH = 5000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public ErrorGroupingJob(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    private record Row(long id, long serviceId, Instant ts, String message, String exceptionType, String stackTrace) {}

    private static final class Group {
        final long serviceId;
        final Fingerprints.Key key;
        final List<Long> logIds = new ArrayList<>();
        Row first;
        Row last;
        String stackTrace;
        String exceptionType;

        Group(long serviceId, Fingerprints.Key key) {
            this.serviceId = serviceId;
            this.key = key;
        }
    }

    @Scheduled(
            initialDelayString = "${incidentradar.worker.error-grouping-interval-ms:10000}",
            fixedDelayString = "${incidentradar.worker.error-grouping-interval-ms:10000}")
    public void run() {
        try {
            int grouped;
            do {
                grouped = groupNew();
            } while (grouped == BATCH); // catch up a backlog without waiting for the next run
        } catch (RuntimeException e) {
            log.error("Error grouping failed", e);
        }
    }

    /** Groups the next batch of new ERROR logs; returns how many logs it read. */
    public int groupNew() {
        Integer read = transaction.execute(status -> {
            Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, LOCK_ID);
            if (!Boolean.TRUE.equals(locked)) {
                return 0;
            }
            long cursor = jdbc.queryForObject(
                    "SELECT last_log_id FROM error_grouping_cursor WHERE id = 1 FOR UPDATE", Long.class);
            var rows = jdbc.query(
                    """
                    SELECT id, service_id, ts, message, exception_type, stack_trace FROM log_events
                    WHERE level = 'ERROR' AND id > ? ORDER BY id LIMIT ?
                    """,
                    (rs, i) -> new Row(
                            rs.getLong("id"),
                            rs.getLong("service_id"),
                            rs.getTimestamp("ts").toInstant(),
                            rs.getString("message"),
                            rs.getString("exception_type"),
                            rs.getString("stack_trace")),
                    cursor,
                    BATCH);
            if (rows.isEmpty()) {
                return 0;
            }
            Map<String, Group> groups = new LinkedHashMap<>();
            for (var row : rows) {
                var key = Fingerprints.of(row.message(), row.exceptionType(), row.stackTrace());
                var group = groups.computeIfAbsent(
                        row.serviceId() + ":" + key.fingerprint(), k -> new Group(row.serviceId(), key));
                group.logIds.add(row.id());
                if (group.first == null || row.ts().isBefore(group.first.ts())) {
                    group.first = row;
                }
                if (group.last == null || !row.ts().isBefore(group.last.ts())) {
                    group.last = row;
                }
                if (group.stackTrace == null && row.stackTrace() != null) {
                    group.stackTrace = row.stackTrace();
                }
                if (group.exceptionType == null && row.exceptionType() != null) {
                    group.exceptionType = row.exceptionType();
                }
            }
            for (var group : groups.values()) {
                save(group);
            }
            jdbc.update(
                    "UPDATE error_grouping_cursor SET last_log_id = ? WHERE id = 1",
                    rows.getLast().id());
            return rows.size();
        });
        return read == null ? 0 : read;
    }

    private void save(Group g) {
        long groupId = jdbc.queryForObject(
                """
                INSERT INTO error_groups (service_id, fingerprint, title, exception_type, culprit, occurrences,
                                          first_seen, last_seen, first_version, last_version, sample_message, stack_trace)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (service_id, fingerprint) DO UPDATE SET
                    occurrences = error_groups.occurrences + EXCLUDED.occurrences,
                    first_seen = LEAST(error_groups.first_seen, EXCLUDED.first_seen),
                    last_seen = GREATEST(error_groups.last_seen, EXCLUDED.last_seen),
                    last_version = CASE WHEN EXCLUDED.last_seen >= error_groups.last_seen
                                        THEN COALESCE(EXCLUDED.last_version, error_groups.last_version)
                                        ELSE error_groups.last_version END,
                    sample_message = CASE WHEN EXCLUDED.last_seen >= error_groups.last_seen
                                          THEN EXCLUDED.sample_message ELSE error_groups.sample_message END,
                    stack_trace = COALESCE(error_groups.stack_trace, EXCLUDED.stack_trace),
                    -- fixed, then seen again after the fix: a regression
                    status = CASE WHEN error_groups.status = 'RESOLVED' AND EXCLUDED.last_seen > error_groups.resolved_at
                                  THEN 'UNRESOLVED' ELSE error_groups.status END,
                    regressed_at = CASE WHEN error_groups.status = 'RESOLVED' AND EXCLUDED.last_seen > error_groups.resolved_at
                                        THEN now() ELSE error_groups.regressed_at END,
                    resolved_at = CASE WHEN error_groups.status = 'RESOLVED' AND EXCLUDED.last_seen > error_groups.resolved_at
                                       THEN NULL ELSE error_groups.resolved_at END
                RETURNING id
                """,
                Long.class,
                g.serviceId,
                g.key.fingerprint(),
                g.key.title(),
                g.exceptionType,
                g.key.culprit(),
                g.logIds.size(),
                Timestamp.from(g.first.ts()),
                Timestamp.from(g.last.ts()),
                versionAt(g.serviceId, g.first.ts()),
                versionAt(g.serviceId, g.last.ts()),
                g.last.message(),
                g.stackTrace);
        Long[] ids = g.logIds.toArray(Long[]::new);
        jdbc.update("UPDATE log_events SET error_group_id = ? WHERE id = ANY (?)", ps -> {
            ps.setLong(1, groupId);
            Array array = ps.getConnection().createArrayOf("bigint", ids);
            ps.setArray(2, array);
        });
    }

    /** The version deployed on the service at that time, if deployments are reported. */
    private String versionAt(long serviceId, Instant at) {
        var versions = jdbc.queryForList(
                "SELECT version FROM deployments WHERE service_id = ? AND ts <= ? ORDER BY ts DESC LIMIT 1",
                String.class,
                serviceId,
                Timestamp.from(at));
        return versions.isEmpty() ? null : versions.getFirst();
    }
}
