package com.incidentradar.api.live;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pushes incident changes to the browsers of their organization (Server-Sent Events), instead of every browser
 * polling. PostgreSQL announces each change (trigger of migration V13, {@code pg_notify}); one connection per API
 * instance listens, so every instance pushes to its own browsers whichever process made the change.
 *
 * <p>If the database connection drops, the listener reconnects and tells the browsers to refresh everything
 * ({@code resync}), since changes may have been missed meanwhile. Browsers keep a slow poll as a safety net.
 */
@Component
public class LiveEvents implements SmartLifecycle {

    static final String CHANNEL = "ir_incidents";
    static final Duration EMITTER_TIMEOUT = Duration.ofMinutes(30);
    private static final Logger log = LoggerFactory.getLogger(LiveEvents.class);

    private final DataSource dataSource;
    private final JsonMapper json;
    private final Map<Long, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private volatile boolean running;
    private Thread listener;

    public LiveEvents(DataSource dataSource, JsonMapper json) {
        this.dataSource = dataSource;
        this.json = json;
    }

    /** A browser of this organization subscribes; the emitter is forgotten when it disconnects or times out. */
    public SseEmitter subscribe(long organizationId) {
        var emitter = new SseEmitter(EMITTER_TIMEOUT.toMillis());
        var set = emitters.computeIfAbsent(organizationId, id -> new CopyOnWriteArraySet<>());
        set.add(emitter);
        Runnable remove = () -> set.remove(emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        send(emitter, "ready", Map.of());
        return emitter;
    }

    /** Sent by the listener for each notification; also used directly by tests. */
    void publish(long organizationId, String event, Object data) {
        var set = emitters.get(organizationId);
        if (set != null) {
            set.forEach(emitter -> send(emitter, event, data));
        }
    }

    private void publishAll(String event) {
        emitters.values().forEach(set -> set.forEach(emitter -> send(emitter, event, Map.of())));
    }

    private void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            emitter.completeWithError(e); // the browser went away; onError forgets it
        }
    }

    /** Keeps idle connections open through proxies (a comment line every 25 s). */
    @Scheduled(fixedDelay = 25_000, initialDelay = 25_000)
    void heartbeat() {
        emitters.values()
                .forEach(set -> set.forEach(emitter -> {
                    try {
                        emitter.send(SseEmitter.event().comment("keep-alive"));
                    } catch (IOException | IllegalStateException e) {
                        emitter.completeWithError(e);
                    }
                }));
    }

    int subscribers() {
        return emitters.values().stream().mapToInt(Set::size).sum();
    }

    // --- PostgreSQL listener -------------------------------------------------------------------------

    @Override
    public void start() {
        running = true;
        listener = Thread.ofPlatform().name("live-events-listener").daemon().start(this::listen);
    }

    @Override
    public void stop() {
        running = false;
        if (listener != null) {
            listener.interrupt();
        }
        emitters.values().forEach(set -> set.forEach(SseEmitter::complete));
        emitters.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void listen() {
        boolean reconnecting = false;
        while (running) {
            try (Connection connection = dataSource.getConnection()) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("LISTEN " + CHANNEL);
                }
                if (!connection.getAutoCommit()) {
                    connection.commit();
                }
                if (reconnecting) {
                    publishAll("resync");
                    reconnecting = false;
                }
                var pg = connection.unwrap(PGConnection.class);
                while (running) {
                    var notifications = pg.getNotifications(5_000);
                    if (notifications == null) {
                        continue;
                    }
                    for (var notification : notifications) {
                        dispatch(notification.getParameter());
                    }
                }
            } catch (SQLException e) {
                if (running) {
                    log.warn("Live events listener lost its connection, reconnecting: {}", e.getMessage());
                    reconnecting = true;
                    pause();
                }
            }
        }
    }

    private void dispatch(String payload) {
        try {
            JsonNode change = json.readTree(payload);
            long organizationId = change.path("organizationId").asLong();
            if ("war-room".equals(change.path("kind").asString(""))) {
                publish(organizationId, "war-room", change); // a chat message: {id (incident), messageId}
                return;
            }
            publish(organizationId, change.path("opened").asBoolean() ? "incident-opened" : "incident-changed", change);
        } catch (RuntimeException e) {
            log.warn("Ignoring malformed live event: {}", e.getMessage());
        }
    }

    private void pause() {
        try {
            Thread.sleep(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
