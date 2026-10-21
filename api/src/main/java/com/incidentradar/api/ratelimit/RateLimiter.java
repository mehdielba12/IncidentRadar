package com.incidentradar.api.ratelimit;

import java.time.Duration;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Token buckets stored in PostgreSQL, so every API instance shares the same limits.
 *
 * <p>A bucket holds up to {@code capacity} tokens and refills continuously at {@code capacity / period}.
 * Refill, check and consumption happen in one atomic upsert: two instances updating the same bucket
 * are serialised by the row lock, and no read-modify-write race is possible.
 */
@Component
public class RateLimiter {

    /** Limit policy: {@code capacity} requests, refilled over {@code period}. */
    public record Limit(int capacity, Duration period) {
        double perSecond() {
            return capacity / (period.toMillis() / 1000d);
        }
    }

    /** @param retryAfterSeconds 0 when allowed, otherwise when one token will be available */
    public record Decision(boolean allowed, long retryAfterSeconds) {}

    private static final String REFILLED =
            "LEAST(:capacity, b.tokens + EXTRACT(EPOCH FROM (clock_timestamp() - b.updated_at)) * :rate)";

    private final NamedParameterJdbcTemplate jdbc;

    public RateLimiter(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Consumes one token if available. */
    public Decision tryAcquire(String key, Limit limit) {
        var params = params(key, limit);
        var row = jdbc.queryForMap("""
                INSERT INTO rate_limit_buckets AS b (bucket_key, tokens, updated_at, last_allowed)
                VALUES (:key, :capacity - 1, clock_timestamp(), TRUE)
                ON CONFLICT (bucket_key) DO UPDATE SET
                    last_allowed = %1$s >= 1,
                    tokens = CASE WHEN %1$s >= 1 THEN %1$s - 1 ELSE %1$s END,
                    updated_at = clock_timestamp()
                RETURNING last_allowed, tokens
                """.formatted(REFILLED), params);
        boolean allowed = (Boolean) row.get("last_allowed");
        return new Decision(allowed, allowed ? 0 : retryAfter(((Number) row.get("tokens")).doubleValue(), limit));
    }

    /** Whether one token is available, without consuming it. */
    public Decision check(String key, Limit limit) {
        var tokens = jdbc.query(
                "SELECT " + REFILLED + " FROM rate_limit_buckets b WHERE b.bucket_key = :key",
                params(key, limit),
                (rs, n) -> rs.getDouble(1));
        double available = tokens.isEmpty() ? limit.capacity() : tokens.getFirst();
        return available >= 1 ? new Decision(true, 0) : new Decision(false, retryAfter(available, limit));
    }

    /** Forgets a bucket, e.g. after a successful login. */
    public void reset(String key) {
        jdbc.update("DELETE FROM rate_limit_buckets WHERE bucket_key = :key", new MapSqlParameterSource("key", key));
    }

    private static MapSqlParameterSource params(String key, Limit limit) {
        return new MapSqlParameterSource()
                .addValue("key", key)
                .addValue("capacity", (double) limit.capacity())
                .addValue("rate", limit.perSecond());
    }

    private static long retryAfter(double tokens, Limit limit) {
        return Math.max(1, (long) Math.ceil((1 - tokens) / limit.perSecond()));
    }
}
