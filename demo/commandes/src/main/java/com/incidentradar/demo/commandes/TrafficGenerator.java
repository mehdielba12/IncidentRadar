package com.incidentradar.demo.commandes;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Simulated customers, so the demo dashboard always has traffic: a few requests per second on
 * both services, including some normal 404s and stock conflicts.
 */
@Component
@ConditionalOnProperty(name = "demo.traffic.enabled", havingValue = "true")
class TrafficGenerator {

    private final RestClient self;
    private final RestClient catalogue;

    TrafficGenerator(@Value("${server.port}") int port, @Value("${catalogue.url}") String catalogueUrl) {
        this.self = Http.client("http://localhost:" + port);
        this.catalogue = Http.client(catalogueUrl);
    }

    @Scheduled(initialDelay = 5_000, fixedDelayString = "${demo.traffic.delay-ms:250}")
    void simulateCustomer() {
        var random = ThreadLocalRandom.current();
        try {
            int action = random.nextInt(10);
            if (action < 6) {
                long productId = random.nextInt(1, 14); // 13 does not exist: a normal 404
                self.post()
                        .uri("/api/orders")
                        .body(Map.of("productId", productId, "quantity", random.nextInt(1, 4)))
                        .retrieve()
                        .toBodilessEntity();
            } else if (action < 9) {
                catalogue.get().uri("/api/products").retrieve().toBodilessEntity();
            } else {
                self.get()
                        .uri("/api/orders/{id}", random.nextInt(1, 50))
                        .retrieve()
                        .toBodilessEntity();
            }
        } catch (RestClientException expected) {
            // 4xx/5xx are part of the simulated traffic; the services record them.
        }
    }
}
