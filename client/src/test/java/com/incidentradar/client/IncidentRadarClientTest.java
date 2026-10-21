package com.incidentradar.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class IncidentRadarClientTest {

    private static final String KEY = "ir_abcdefgh_" + "s".repeat(43);

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();

    /** Fake IncidentRadar: answers with the status given by {@code statuses}, accepting everything on 202. */
    private String startServer(IntSupplier statuses) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/ingest/batch", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            keys.add(exchange.getRequestHeaders().getFirst("X-Ingestion-Key"));
            int status = statuses.getAsInt();
            int events = body.split("\"eventId\"").length - 1;
            byte[] response = status == 202
                    ? "{\"accepted\":%d,\"duplicates\":0,\"rejected\":[]}"
                            .formatted(events)
                            .getBytes()
                    : new byte[0];
            exchange.sendResponseHeaders(status, response.length == 0 ? -1 : response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private IncidentRadarClient.Builder client(String url) {
        return IncidentRadarClient.builder(url, KEY)
                .flushInterval(Duration.ofHours(1)) // flushed explicitly by the tests
                .backoff(Duration.ofMillis(5), Duration.ofMillis(20));
    }

    @Test
    void sendsEventsInOneBatchWithTheKey() throws IOException {
        String url = startServer(() -> 202);
        try (var client = client(url).build()) {
            client.request("/api/orders/{id}", 200, 42, "req-1");
            client.log("ERROR", "Payment failed", "req-1");
            client.deployment("1.2.0", null);
            client.flush();

            assertThat(bodies).hasSize(1);
            assertThat(bodies.getFirst())
                    .contains("\"type\":\"request\"", "\"route\":\"/api/orders/{id}\"", "\"durationMs\":42")
                    .contains("\"requestId\":\"req-1\"", "\"version\":\"1.2.0\"")
                    .contains("\"durationMs\":42,\"requestId\":\"req-1\"");
            assertThat(keys).containsExactly(KEY);
            assertThat(client.stats().sent()).isEqualTo(3);
        }
    }

    @Test
    void escapesMessagesAsValidJson() throws IOException {
        String url = startServer(() -> 202);
        try (var client = client(url).build()) {
            client.log("WARN", "quote \" backslash \\ newline\n tab\t ctrl\u0001", null);
            client.flush();

            assertThat(bodies.getFirst()).contains("quote \\\" backslash \\\\ newline\\n tab\\t ctrl\\u0001");
        }
    }

    @Test
    void retriesTransientFailuresThenSucceeds() throws IOException {
        var calls = new AtomicInteger();
        String url = startServer(() -> calls.incrementAndGet() <= 2 ? 503 : 202);
        try (var client = client(url).build()) {
            client.heartbeat();
            client.flush();

            assertThat(calls).hasValue(3);
            assertThat(client.stats().sent()).isEqualTo(1);
            assertThat(client.stats().lost()).isZero();
            // The retried batch is identical, so the server can deduplicate it by eventId.
            assertThat(bodies).hasSize(3).allMatch(b -> b.equals(bodies.getFirst()));
        }
    }

    @Test
    void dropsAndCountsABatchAfterTheLastRetry() throws IOException {
        String url = startServer(() -> 503);
        try (var client = client(url).maxAttempts(3).build()) {
            client.heartbeat();
            client.heartbeat();
            client.flush();

            assertThat(bodies).hasSize(3);
            assertThat(client.stats().droppedAfterRetries()).isEqualTo(2);
        }
    }

    @Test
    void doesNotRetryWhenTheKeyIsRefused() throws IOException {
        String url = startServer(() -> 401);
        try (var client = client(url).build()) {
            client.heartbeat();
            client.flush();

            assertThat(bodies).hasSize(1);
            assertThat(client.stats().rejected()).isEqualTo(1);
        }
    }

    @Test
    void neverBlocksWhenTheBufferIsFull() {
        // Nothing listens on this port: events pile up in the buffer.
        try (var client =
                client("http://127.0.0.1:9").bufferCapacity(10).maxAttempts(1).build()) {
            for (int i = 0; i < 25; i++) {
                client.heartbeat();
            }
            assertThat(client.stats().buffered()).isLessThanOrEqualTo(10);
            assertThat(client.stats().droppedBufferFull()).isGreaterThanOrEqualTo(15);
        }
    }

    @Test
    void splitsLargeBuffersIntoBatches() throws IOException {
        String url = startServer(() -> 202);
        try (var client = client(url).batchSize(10).build()) {
            for (int i = 0; i < 25; i++) {
                client.heartbeat();
            }
            client.flush();

            assertThat(client.stats().sent()).isEqualTo(25);
            assertThat(bodies.size()).isGreaterThanOrEqualTo(3);
        }
    }

    @Test
    void backoffGrowsAndIsCapped() {
        try (var client = IncidentRadarClient.builder("http://127.0.0.1:9", KEY)
                .backoff(Duration.ofMillis(100), Duration.ofMillis(1000))
                .build()) {
            assertThat(client.backoff(1).toMillis()).isBetween(50L, 100L);
            assertThat(client.backoff(3).toMillis()).isBetween(200L, 400L);
            assertThat(client.backoff(10).toMillis()).isBetween(500L, 1000L);
        }
    }
}
