package com.incidentradar.demo.catalogue;

import com.incidentradar.demo.support.Chaos;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Demo shop: product catalogue, monitored by IncidentRadar through the client-spring module. */
@SpringBootApplication
@Import(Chaos.class)
public class CatalogueApplication {

    public static void main(String[] args) {
        SpringApplication.run(CatalogueApplication.class, args);
    }

    public record Product(long id, String name, BigDecimal price, int stock) {}

    @RestController
    @RequestMapping("/api/products")
    static class ProductController {

        private static final List<Product> PRODUCTS = List.of(
                new Product(1, "Clavier mécanique", new BigDecimal("649.00"), 42),
                new Product(2, "Souris sans fil", new BigDecimal("199.00"), 120),
                new Product(3, "Écran 27 pouces", new BigDecimal("2490.00"), 15),
                new Product(4, "Casque audio", new BigDecimal("899.00"), 33),
                new Product(5, "Webcam HD", new BigDecimal("459.00"), 0),
                new Product(6, "Station d'accueil USB-C", new BigDecimal("1190.00"), 8),
                new Product(7, "Disque SSD 1 To", new BigDecimal("799.00"), 64),
                new Product(8, "Tapis de souris XXL", new BigDecimal("149.00"), 200),
                new Product(9, "Hub USB", new BigDecimal("229.00"), 75),
                new Product(10, "Support d'écran", new BigDecimal("549.00"), 21),
                new Product(11, "Lampe de bureau", new BigDecimal("329.00"), 40),
                new Product(12, "Micro USB", new BigDecimal("1090.00"), 12));

        @GetMapping
        List<Product> list() throws InterruptedException {
            simulateWork(20, 60);
            return PRODUCTS;
        }

        @GetMapping("/{id}")
        Product get(@PathVariable long id) throws InterruptedException {
            simulateWork(5, 40);
            return PRODUCTS.stream()
                    .filter(p -> p.id() == id)
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
        }

        private static void simulateWork(int minMs, int maxMs) throws InterruptedException {
            Thread.sleep(ThreadLocalRandom.current().nextInt(minMs, maxMs));
        }
    }
}
