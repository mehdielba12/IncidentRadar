package com.incidentradar.worker.uptime;

import com.incidentradar.worker.notification.WebhookAddressPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the uptime checks that are due: an HTTP request from the worker, like a visitor's, and one result row each.
 * The UPTIME rule then reads the results. Checks are claimed with {@code FOR UPDATE SKIP LOCKED}, so several workers
 * share them without running one twice; they run in parallel (virtual threads), each bounded by its own timeout.
 */
@Component
public class UptimeJob {

    private static final Logger log = LoggerFactory.getLogger(UptimeJob.class);
    static final int BATCH = 100;
    /** Enough of the body to find a keyword in a page; a check never downloads a whole file. */
    static final int MAX_BODY_BYTES = 1_000_000;

    record Check(long id, String url, String method, Integer expectedStatus, String keyword, int timeoutMs) {}

    record Result(long checkId, Instant at, boolean ok, Integer statusCode, Integer latencyMs, String error) {}

    private final JdbcTemplate jdbc;
    private final boolean allowPrivateTargets;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public UptimeJob(
            JdbcTemplate jdbc,
            @Value("${incidentradar.uptime.allow-private-targets:false}") boolean allowPrivateTargets) {
        this.jdbc = jdbc;
        this.allowPrivateTargets = allowPrivateTargets;
    }

    @Scheduled(
            initialDelayString = "${incidentradar.worker.uptime-interval-ms:5000}",
            fixedDelayString = "${incidentradar.worker.uptime-interval-ms:5000}")
    public void run() {
        try {
            runDue(Instant.now());
        } catch (RuntimeException e) {
            log.error("Uptime checks failed", e);
        }
    }

    /** Runs the checks due at {@code now}; returns how many ran. */
    public int runDue(Instant now) {
        // Claiming = stamping last_run_at, committed at once: a slow check never holds a lock.
        var due = jdbc.query(
                """
                UPDATE uptime_checks SET last_run_at = ?
                WHERE id IN (SELECT id FROM uptime_checks
                             WHERE enabled AND (last_run_at IS NULL OR last_run_at <= CAST(? AS timestamptz) - make_interval(secs => interval_seconds))
                             ORDER BY last_run_at NULLS FIRST LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id, url, method, expected_status, keyword, timeout_ms
                """,
                (rs, i) -> new Check(
                        rs.getLong("id"),
                        rs.getString("url"),
                        rs.getString("method"),
                        (Integer) rs.getObject("expected_status"),
                        rs.getString("keyword"),
                        rs.getInt("timeout_ms")),
                Timestamp.from(now),
                Timestamp.from(now),
                BATCH);
        if (due.isEmpty()) {
            return 0;
        }
        var results = new ArrayList<Result>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Result>> futures =
                    due.stream().map(c -> executor.submit(() -> probe(c, now))).toList();
            for (int i = 0; i < futures.size(); i++) {
                try {
                    results.add(futures.get(i).get());
                } catch (ExecutionException e) {
                    results.add(new Result(
                            due.get(i).id(),
                            now,
                            false,
                            null,
                            null,
                            truncate(e.getCause().toString())));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return 0;
                }
            }
        }
        jdbc.batchUpdate(
                "INSERT INTO uptime_results (check_id, ts, ok, status_code, latency_ms, error) VALUES (?, ?, ?, ?, ?, ?)",
                results,
                results.size(),
                (ps, r) -> {
                    ps.setLong(1, r.checkId());
                    ps.setTimestamp(2, Timestamp.from(r.at()));
                    ps.setBoolean(3, r.ok());
                    ps.setObject(4, r.statusCode());
                    ps.setObject(5, r.latencyMs());
                    ps.setString(6, r.error());
                });
        return results.size();
    }

    Result probe(Check check, Instant at) {
        URI uri;
        try {
            uri = URI.create(check.url());
            if (!allowPrivateTargets) {
                WebhookAddressPolicy.check(uri);
            }
        } catch (IllegalArgumentException | IOException e) {
            return new Result(check.id(), at, false, null, null, truncate(e.getMessage()));
        }
        var request = HttpRequest.newBuilder(uri)
                .method(check.method(), HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofMillis(check.timeoutMs()))
                .header("User-Agent", "IncidentRadar-Uptime/1.0")
                .build();
        long start = System.nanoTime();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            String body;
            try (InputStream in = response.body()) {
                body = check.keyword().isEmpty() || "HEAD".equals(check.method())
                        ? ""
                        : new String(in.readNBytes(MAX_BODY_BYTES), StandardCharsets.UTF_8);
            }
            int latency = (int) Duration.ofNanos(System.nanoTime() - start).toMillis();
            int status = response.statusCode();
            boolean statusOk = check.expectedStatus() == null ? status < 400 : status == check.expectedStatus();
            if (!statusOk) {
                return new Result(check.id(), at, false, status, latency, "HTTP " + status);
            }
            if (!check.keyword().isEmpty() && !"HEAD".equals(check.method()) && !body.contains(check.keyword())) {
                return new Result(
                        check.id(), at, false, status, latency, truncate("Mot-clé absent : " + check.keyword()));
            }
            return new Result(check.id(), at, true, status, latency, null);
        } catch (HttpTimeoutException e) {
            return new Result(
                    check.id(), at, false, null, check.timeoutMs(), "Délai dépassé (" + check.timeoutMs() + " ms)");
        } catch (IOException e) {
            return new Result(check.id(), at, false, null, null, truncate(describe(e)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(check.id(), at, false, null, null, "Interrompu");
        }
    }

    private static String describe(IOException e) {
        String message = e.getMessage();
        if (e instanceof java.net.ConnectException) {
            // The JDK reports an unknown host as a connection failure caused by an unresolved address.
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof java.nio.channels.UnresolvedAddressException
                        || cause instanceof java.net.UnknownHostException) {
                    return "Hôte introuvable";
                }
            }
            return "Connexion refusée";
        }
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 300 ? s : s.substring(0, 297) + "…";
    }
}
