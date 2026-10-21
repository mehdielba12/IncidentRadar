package com.incidentradar.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends logs, HTTP measurements, heartbeats and deployments to IncidentRadar.
 *
 * <p>Recording an event never blocks and never throws: events go to a bounded buffer that a
 * background thread sends in batches. When the buffer is full, or when a batch still fails after
 * the last retry, events are dropped and counted (see {@link #stats()}): monitoring must never take
 * the monitored application down.
 *
 * <pre>{@code
 * var client = IncidentRadarClient.builder("https://radar.example.com", System.getenv("INCIDENTRADAR_KEY"))
 *         .heartbeatInterval(Duration.ofSeconds(15))
 *         .build();
 * client.request("/api/orders/{id}", 200, 42);
 * client.close(); // flushes what is left
 * }</pre>
 */
public final class IncidentRadarClient implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(IncidentRadarClient.class.getName());
    private static final Pattern ACCEPTED = Pattern.compile("\"accepted\"\\s*:\\s*(\\d+)");
    private static final Pattern DUPLICATES = Pattern.compile("\"duplicates\"\\s*:\\s*(\\d+)");

    private final URI endpoint;
    private final String key;
    private final Builder config;
    private final Clock clock;
    private final HttpClient http;
    private final BlockingQueue<Event> buffer;
    private final ScheduledExecutorService scheduler;
    private final Object sendLock = new Object();

    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong droppedBufferFull = new AtomicLong();
    private final AtomicLong droppedAfterRetries = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private volatile boolean closed;

    private IncidentRadarClient(Builder b) {
        this.endpoint = URI.create(b.baseUrl.replaceAll("/+$", "") + "/api/ingest/batch");
        this.key = b.key;
        this.config = b;
        this.clock = b.clock;
        this.http = HttpClient.newBuilder().connectTimeout(b.requestTimeout).build();
        this.buffer = new ArrayBlockingQueue<>(b.bufferCapacity);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "incidentradar-client");
            t.setDaemon(true);
            return t;
        });
        long flushMs = b.flushInterval.toMillis();
        scheduler.scheduleWithFixedDelay(this::flushQuietly, flushMs, flushMs, TimeUnit.MILLISECONDS);
        if (b.heartbeatInterval != null) {
            long hbMs = b.heartbeatInterval.toMillis();
            scheduler.scheduleAtFixedRate(this::heartbeat, 0, hbMs, TimeUnit.MILLISECONDS);
        }
    }

    public static Builder builder(String baseUrl, String ingestionKey) {
        return new Builder(baseUrl, ingestionKey);
    }

    /** Records a log line. {@code level} is TRACE, DEBUG, INFO, WARN or ERROR. */
    public void log(String level, String message, String requestId) {
        enqueue(Event.log(clock.instant(), level, truncate(message, 8192), requestId));
    }

    /**
     * Records a business metric: what the application does, such as {@code metric("orders", 1)} for each order or
     * {@code metric("cart_value", 450.0)}. IncidentRadar charts it against the day before and alerts on drops.
     *
     * @param name lowercase letters, digits, {@code _} and {@code .}, starting with a letter (at most 64)
     */
    public void metric(String name, double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return;
        }
        enqueue(Event.metric(clock.instant(), name, value));
    }

    /**
     * Records one log line with the exception it reports: its class and stack trace let IncidentRadar group the
     * occurrences of the same error.
     */
    public void log(String level, String message, String requestId, String exceptionType, String stackTrace) {
        enqueue(Event.log(
                clock.instant(),
                level,
                truncate(message, 8192),
                requestId,
                exceptionType == null ? null : truncate(exceptionType, 200),
                stackTrace == null ? null : truncate(stackTrace, 16_000)));
    }

    /**
     * Records one handled HTTP request. {@code route} must be the normalised route
     * ({@code /api/orders/{id}}), never the raw path, to keep cardinality low and ids out of the data.
     */
    public void request(String route, int status, long durationMs) {
        request(route, status, durationMs, null);
    }

    /**
     * Same, with the request id: when the same id is measured by two services, IncidentRadar learns that
     * one calls the other and draws the dependency on the service map.
     */
    public void request(String route, int status, long durationMs, String requestId) {
        enqueue(Event.request(clock.instant(), route, status, durationMs, requestId));
    }

    public void heartbeat() {
        enqueue(Event.heartbeat(clock.instant()));
    }

    public void deployment(String version, String description) {
        enqueue(Event.deployment(clock.instant(), version, description));
    }

    public ClientStats stats() {
        return new ClientStats(
                sent.get(), droppedBufferFull.get(), droppedAfterRetries.get(), rejected.get(), buffer.size());
    }

    private void enqueue(Event event) {
        if (closed) {
            return;
        }
        if (!buffer.offer(event)) {
            droppedBufferFull.incrementAndGet();
            return;
        }
        if (buffer.size() >= config.batchSize) {
            scheduler.execute(this::flushQuietly);
        }
    }

    /** Sends every buffered event now, in batches. Called periodically and on close. */
    public void flush() {
        synchronized (sendLock) {
            List<Event> batch = new ArrayList<>(config.batchSize);
            while (buffer.drainTo(batch, config.batchSize) > 0) {
                send(batch);
                batch.clear();
            }
        }
    }

    private void flushQuietly() {
        try {
            flush();
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "IncidentRadar flush failed", e);
        }
    }

    private void send(List<Event> batch) {
        var body = new StringBuilder(batch.size() * 160).append("{\"events\":[");
        for (int i = 0; i < batch.size(); i++) {
            if (i > 0) {
                body.append(',');
            }
            batch.get(i).writeJson(body);
        }
        body.append("]}");
        var request = HttpRequest.newBuilder(endpoint)
                .timeout(config.requestTimeout)
                .header("Content-Type", "application/json")
                .header("X-Ingestion-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        for (int attempt = 1; ; attempt++) {
            int status;
            String response;
            try {
                var res = http.send(request, HttpResponse.BodyHandlers.ofString());
                status = res.statusCode();
                response = res.body();
            } catch (IOException e) {
                status = -1;
                response = e.toString();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                droppedAfterRetries.addAndGet(batch.size());
                return;
            }

            if (status == 202) {
                long stored = number(ACCEPTED, response) + number(DUPLICATES, response);
                sent.addAndGet(stored);
                rejected.addAndGet(batch.size() - stored);
                return;
            }
            boolean retryable = status == -1 || status == 429 || status >= 500;
            if (!retryable) {
                // 400, 401, 413: sending the same batch again would fail the same way.
                rejected.addAndGet(batch.size());
                LOG.log(System.Logger.Level.WARNING, "IncidentRadar refused a batch (HTTP {0})", status);
                return;
            }
            if (attempt >= config.maxAttempts || closed && attempt >= 2) {
                droppedAfterRetries.addAndGet(batch.size());
                LOG.log(
                        System.Logger.Level.WARNING,
                        "IncidentRadar unreachable, {0} events dropped: {1}",
                        batch.size(),
                        response);
                return;
            }
            sleep(backoff(attempt));
        }
    }

    /** Exponential backoff with full jitter: 0..base*2^(attempt-1), capped. */
    Duration backoff(int attempt) {
        long cap = Math.min(config.maxBackoff.toMillis(), config.initialBackoff.toMillis() << (attempt - 1));
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(cap / 2, cap + 1));
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static long number(Pattern pattern, String json) {
        Matcher m = pattern.matcher(json == null ? "" : json);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Stops background sending after a last flush. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        scheduler.shutdown();
        try {
            scheduler.awaitTermination(config.requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        flushQuietly();
    }

    public static final class Builder {
        private final String baseUrl;
        private final String key;
        private int bufferCapacity = 10_000;
        private int batchSize = 100;
        private Duration flushInterval = Duration.ofSeconds(2);
        private Duration heartbeatInterval;
        private int maxAttempts = 5;
        private Duration initialBackoff = Duration.ofSeconds(1);
        private Duration maxBackoff = Duration.ofSeconds(30);
        private Duration requestTimeout = Duration.ofSeconds(10);
        private Clock clock = Clock.systemUTC();

        private Builder(String baseUrl, String key) {
            this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
            this.key = Objects.requireNonNull(key, "ingestionKey");
        }

        /** Maximum events waiting to be sent; beyond it new events are dropped and counted. */
        public Builder bufferCapacity(int capacity) {
            this.bufferCapacity = positive(capacity);
            return this;
        }

        /** Events per request, at most 500 (the server limit). */
        public Builder batchSize(int size) {
            this.batchSize = Math.min(500, positive(size));
            return this;
        }

        public Builder flushInterval(Duration interval) {
            this.flushInterval = interval;
            return this;
        }

        /** Sends a heartbeat at this interval; null (the default) disables automatic heartbeats. */
        public Builder heartbeatInterval(Duration interval) {
            this.heartbeatInterval = interval;
            return this;
        }

        public Builder maxAttempts(int attempts) {
            this.maxAttempts = positive(attempts);
            return this;
        }

        public Builder backoff(Duration initial, Duration max) {
            this.initialBackoff = initial;
            this.maxBackoff = max;
            return this;
        }

        public Builder requestTimeout(Duration timeout) {
            this.requestTimeout = timeout;
            return this;
        }

        Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        public IncidentRadarClient build() {
            return new IncidentRadarClient(this);
        }

        private static int positive(int value) {
            if (value <= 0) {
                throw new IllegalArgumentException("must be positive");
            }
            return value;
        }
    }
}
