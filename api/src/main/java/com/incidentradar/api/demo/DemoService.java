package com.incidentradar.api.demo;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/** Failures started by visitors of the public demo: one at a time, then a pause, for every API instance. */
@Service
public class DemoService {

    private static final Logger log = LoggerFactory.getLogger(DemoService.class);

    public record Run(DemoScenario scenario, Instant startedAt, Instant endsAt) {}

    /**
     * @param current         the failure in progress, if any
     * @param nextAvailableAt when a visitor may start the next one (now or in the past: available)
     * @param runsLastDay     failures started by visitors in the last 24 hours
     */
    public record Status(boolean enabled, Run current, Instant nextAvailableAt, long runsLastDay) {
        static final Status DISABLED = new Status(false, null, null, 0);
    }

    private final DemoProperties properties;
    private final FailureInjector injector;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public DemoService(DemoProperties properties, FailureInjector injector, NamedParameterJdbcTemplate jdbc) {
        this.properties = properties;
        this.injector = injector;
        this.jdbc = jdbc;
        this.clock = Clock.systemUTC();
    }

    @Transactional(readOnly = true)
    public Status status() {
        if (!properties.enabled()) {
            return Status.DISABLED;
        }
        Instant now = clock.instant();
        Run last = lastRun();
        Run current = last != null && last.endsAt().isAfter(now) ? last : null;
        Instant next = last == null ? now : last.endsAt().plus(properties.cooldown());
        Long runs = jdbc.queryForObject(
                "SELECT count(*) FROM demo_runs WHERE started_at > :since",
                new MapSqlParameterSource("since", Timestamp.from(now.minusSeconds(86_400))),
                Long.class);
        return new Status(true, current, next, runs == null ? 0 : runs);
    }

    /**
     * Starts a failure unless one is running or the pause after the last one is not over (429). The lock
     * on the single {@code demo_lock} row makes two simultaneous visitors, even on two API instances,
     * start only one failure.
     */
    @Transactional
    public Run start(DemoScenario scenario) {
        if (!properties.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        jdbc.queryForObject(
                "SELECT id FROM demo_lock WHERE id = 1 FOR UPDATE", new MapSqlParameterSource(), Integer.class);
        Instant now = clock.instant();
        Run last = lastRun();
        if (last != null) {
            Instant next = last.endsAt().plus(properties.cooldown());
            if (next.isAfter(now)) {
                throw new DemoBusyException(next.getEpochSecond() - now.getEpochSecond() + 1);
            }
        }
        var run = new Run(scenario, now, now.plus(properties.failureDuration()));
        jdbc.update(
                "INSERT INTO demo_runs (scenario, started_at, ends_at) VALUES (:scenario, :start, :end)",
                new MapSqlParameterSource()
                        .addValue("scenario", scenario.name())
                        .addValue("start", Timestamp.from(run.startedAt()))
                        .addValue("end", Timestamp.from(run.endsAt())));
        try {
            injector.start(scenario, properties.failureDuration());
        } catch (RestClientException e) {
            // Rolls the run back: the next visitor can try again at once.
            log.warn("Demo failure could not be started: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The demo service is unreachable");
        }
        log.info("Demo failure {} started until {}", scenario, run.endsAt());
        return run;
    }

    private Run lastRun() {
        List<Run> runs = jdbc.query(
                "SELECT scenario, started_at, ends_at FROM demo_runs ORDER BY started_at DESC LIMIT 1",
                (rs, i) -> new Run(
                        DemoScenario.valueOf(rs.getString("scenario")),
                        rs.getTimestamp("started_at").toInstant(),
                        rs.getTimestamp("ends_at").toInstant()));
        return runs.isEmpty() ? null : runs.getFirst();
    }

    /** 429 with the number of seconds to wait. */
    public static class DemoBusyException extends ResponseStatusException {
        final long retryAfterSeconds;

        DemoBusyException(long retryAfterSeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "A failure is running or just ended; try again later");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        @Override
        public HttpHeaders getHeaders() {
            var headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
            return headers;
        }
    }
}
