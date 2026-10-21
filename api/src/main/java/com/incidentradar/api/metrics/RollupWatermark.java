package com.incidentradar.api.metrics;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Up to when the worker has rolled requests up per minute ({@code request_minutes}, {@code service_calls}).
 * Reads combine the rollups before this instant with the raw requests after it, usually a minute or two.
 */
@Component
public class RollupWatermark {

    private final JdbcTemplate jdbc;

    public RollupWatermark(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The end of the last rolled-up minute; null before the first rollup. */
    public Instant rolledUntil() {
        Timestamp last = jdbc.queryForObject("SELECT max(minute) FROM request_minutes", Timestamp.class);
        return last == null ? null : last.toInstant().plusSeconds(60);
    }
}
