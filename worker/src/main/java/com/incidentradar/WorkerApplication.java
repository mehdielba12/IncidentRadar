package com.incidentradar;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Background process that aggregates metrics and evaluates alert rules (step 4).
 *
 * <p>Runs separately from the API so that slow evaluations never delay ingestion.
 * The database schema is owned by the API (Flyway); the worker only validates it.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class WorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }
}
