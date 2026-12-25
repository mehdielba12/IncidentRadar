package com.incidentradar.api.ingest;

import com.incidentradar.api.ingest.IngestDtos.IngestEvent;
import com.incidentradar.api.ingest.IngestDtos.IngestResult;
import com.incidentradar.api.ingest.IngestDtos.Rejection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Validates events and stores them with plain JDBC batches: {@code ON CONFLICT DO NOTHING} on
 * (service_id, event_id) makes ingestion idempotent, and batching keeps one round trip per type.
 */
@Service
public class IngestService {

    static final Duration MAX_AGE = Duration.ofDays(7); // older events would be purged anyway
    static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);
    private static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");
    static final java.util.regex.Pattern METRIC_NAME = java.util.regex.Pattern.compile("^[a-z][a-z0-9_.]{0,63}$");
    /** Longer exception details are cut, not rejected: the start of a stack trace is what matters. */
    static final int MAX_EXCEPTION_TYPE = 200;

    static final int MAX_STACK_TRACE = 16_000;

    static String clip(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.strip();
        return v.length() <= max ? v : v.substring(0, max);
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public IngestService(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    IngestService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public IngestResult ingest(long serviceId, List<IngestEvent> events) {
        var rejected = new ArrayList<Rejection>();
        var logs = new ArrayList<IngestEvent>();
        var requests = new ArrayList<IngestEvent>();
        var heartbeats = new ArrayList<IngestEvent>();
        var deployments = new ArrayList<IngestEvent>();
        var metrics = new ArrayList<IngestEvent>();

        Instant now = clock.instant();
        for (int i = 0; i < events.size(); i++) {
            var event = events.get(i);
            String error = validate(event, now);
            if (error != null) {
                rejected.add(new Rejection(i, error));
                continue;
            }
            switch (event.type()) {
                case "log" -> logs.add(event);
                case "request" -> requests.add(event);
                case "heartbeat" -> heartbeats.add(event);
                case "deployment" -> deployments.add(event);
                case "metric" -> metrics.add(event);
                default -> throw new IllegalStateException("validated above");
            }
        }

        int stored = 0;
        stored += insert(
                "INSERT INTO log_events (service_id, event_id, ts, level, message, request_id, exception_type, stack_trace)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (service_id, event_id) DO NOTHING",
                serviceId,
                logs,
                e -> new Object[] {
                    e.level().toUpperCase(Locale.ROOT),
                    e.message(),
                    e.requestId(),
                    clip(e.exceptionType(), MAX_EXCEPTION_TYPE),
                    clip(e.stackTrace(), MAX_STACK_TRACE)
                });
        stored += insert(
                "INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms, request_id)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (service_id, event_id) DO NOTHING",
                serviceId,
                requests,
                e -> new Object[] {e.route(), e.status(), e.durationMs(), e.requestId()});
        stored += insert(
                "INSERT INTO heartbeats (service_id, event_id, ts) VALUES (?, ?, ?)"
                        + " ON CONFLICT (service_id, event_id) DO NOTHING",
                serviceId,
                heartbeats,
                e -> new Object[] {});
        stored += insert(
                "INSERT INTO deployments (service_id, event_id, ts, version, description) VALUES (?, ?, ?, ?, ?)"
                        + " ON CONFLICT (service_id, event_id) DO NOTHING",
                serviceId,
                deployments,
                e -> new Object[] {e.version(), e.description() == null ? "" : e.description()});
        stored += insert(
                "INSERT INTO metric_points (service_id, event_id, ts, name, value) VALUES (?, ?, ?, ?, ?)"
                        + " ON CONFLICT (service_id, event_id) DO NOTHING",
                serviceId,
                metrics,
                e -> new Object[] {e.name(), e.value()});

        int valid = events.size() - rejected.size();
        return new IngestResult(stored, valid - stored, rejected);
    }

    /** Version of the service's latest deployment, or null. */
    public String lastDeploymentVersion(long serviceId) {
        var versions = jdbc.queryForList(
                "SELECT version FROM deployments WHERE service_id = ? ORDER BY ts DESC, id DESC LIMIT 1",
                String.class,
                serviceId);
        return versions.isEmpty() ? null : versions.getFirst();
    }

    private int insert(String sql, long serviceId, List<IngestEvent> events, Function<IngestEvent, Object[]> extra) {
        if (events.isEmpty()) {
            return 0;
        }
        int[][] counts = jdbc.batchUpdate(sql, events, events.size(), (ps, e) -> {
            ps.setLong(1, serviceId);
            ps.setObject(2, e.eventId());
            ps.setTimestamp(3, Timestamp.from(e.timestamp()));
            Object[] values = extra.apply(e);
            for (int i = 0; i < values.length; i++) {
                // PostgreSQL text cannot hold U+0000: one such character in a log line would fail the whole batch,
                // and the client would send it again forever.
                ps.setObject(4 + i, values[i] instanceof String s ? s.replace("\0", "") : values[i]);
            }
        });
        int inserted = 0;
        for (int[] batch : counts) {
            for (int count : batch) {
                inserted += Math.max(count, 0); // 0 when the event id was already present
            }
        }
        return inserted;
    }

    /** Returns null when the event is valid, otherwise the reason it is rejected. */
    static String validate(IngestEvent e, Instant now) {
        if (e == null) {
            return "event is null";
        }
        if (e.eventId() == null) {
            return "eventId is required";
        }
        if (e.timestamp() == null) {
            return "timestamp is required";
        }
        if (e.timestamp().isBefore(now.minus(MAX_AGE))) {
            return "timestamp is older than the 7-day retention";
        }
        if (e.timestamp().isAfter(now.plus(MAX_CLOCK_SKEW))) {
            return "timestamp is in the future";
        }
        if (e.type() == null) {
            return "type is required";
        }
        return switch (e.type()) {
            case "log" -> {
                if (e.level() == null || !LEVELS.contains(e.level().toUpperCase(Locale.ROOT))) {
                    yield "level must be one of " + LEVELS;
                }
                if (e.message() == null || e.message().isBlank()) {
                    yield "message is required";
                }
                if (e.message().length() > 8192) {
                    yield "message exceeds 8192 characters";
                }
                yield e.requestId() != null && e.requestId().length() > 100 ? "requestId exceeds 100 characters" : null;
            }
            case "request" -> {
                if (e.route() == null || !e.route().startsWith("/") || e.route().length() > 200) {
                    yield "route must start with / and be at most 200 characters";
                }
                if (e.status() == null || e.status() < 100 || e.status() > 599) {
                    yield "status must be an HTTP status code";
                }
                if (e.durationMs() == null || e.durationMs() < 0 || e.durationMs() > 3_600_000) {
                    yield "durationMs must be between 0 and 3600000";
                }
                yield e.requestId() != null && e.requestId().length() > 100 ? "requestId exceeds 100 characters" : null;
            }
            case "heartbeat" -> null;
            case "deployment" -> {
                if (e.version() == null || e.version().isBlank() || e.version().length() > 100) {
                    yield "version is required (at most 100 characters)";
                }
                yield e.description() != null && e.description().length() > 500
                        ? "description exceeds 500 characters"
                        : null;
            }
            case "metric" -> {
                if (e.name() == null || !METRIC_NAME.matcher(e.name()).matches()) {
                    yield "name is required: 1 to 64 lowercase letters, digits, _ or ., starting with a letter";
                }
                yield e.value() == null || e.value().isNaN() || e.value().isInfinite()
                        ? "value must be a finite number"
                        : null;
            }
            default -> "unknown type '" + e.type() + "'";
        };
    }
}
