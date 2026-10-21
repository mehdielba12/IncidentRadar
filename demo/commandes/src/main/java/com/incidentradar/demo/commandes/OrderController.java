package com.incidentradar.demo.commandes;

import com.incidentradar.client.IncidentRadarClient;
import com.incidentradar.client.spring.RequestMetricsFilter;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders")
class OrderController {

    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    record Product(long id, String name, BigDecimal price, int stock) {}

    record OrderRequest(long productId, int quantity) {}

    record Order(long id, long productId, String productName, int quantity, BigDecimal total, Instant createdAt) {}

    private final RestClient catalogue;
    private final Map<Long, Order> orders = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();

    private final ObjectProvider<IncidentRadarClient> incidentRadar;

    OrderController(@Value("${catalogue.url}") String catalogueUrl, ObjectProvider<IncidentRadarClient> incidentRadar) {
        this.catalogue = Http.client(catalogueUrl);
        this.incidentRadar = incidentRadar;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Order create(@RequestBody OrderRequest request) {
        if (request.quantity() < 1 || request.quantity() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "quantity must be between 1 and 100");
        }
        Product product;
        try {
            product = catalogue
                    .get()
                    .uri("/api/products/{id}", request.productId())
                    // Propagates the request id, so the catalogue's logs can be matched with ours.
                    .header(RequestMetricsFilter.REQUEST_ID_HEADER, MDC.get(RequestMetricsFilter.MDC_KEY))
                    .retrieve()
                    .body(Product.class);
        } catch (HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown product " + request.productId());
        } catch (RestClientException e) {
            log.error("Catalogue unavailable while creating an order: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Catalogue unavailable");
        }
        if (product == null || product.stock() < request.quantity()) {
            log.warn("Insufficient stock for product {}", request.productId());
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient stock");
        }

        long id = ids.incrementAndGet();
        var order = new Order(
                id,
                product.id(),
                product.name(),
                request.quantity(),
                product.price().multiply(BigDecimal.valueOf(request.quantity())),
                Instant.now());
        orders.put(id, order);
        log.info("Order {} created for product {}", id, product.id());
        // Business metrics: a drop in orders is an incident even when no request fails.
        incidentRadar.ifAvailable(client -> {
            client.metric("orders", 1);
            client.metric("order_amount", order.total().doubleValue());
        });
        return order;
    }

    @GetMapping("/{id}")
    Order get(@PathVariable long id) {
        var order = orders.get(id);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        }
        return order;
    }
}
