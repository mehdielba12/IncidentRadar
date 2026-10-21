package com.incidentradar.api.service;

import com.incidentradar.api.service.ServiceDtos.CreateServiceRequest;
import com.incidentradar.common.organization.Organization;
import com.incidentradar.common.service.Environment;
import com.incidentradar.common.service.IngestionKeyRepository;
import com.incidentradar.common.service.MonitoredServiceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Registers the demo services, in the default organization, and their pre-generated ingestion keys at startup, so the whole
 * demo starts with a single {@code docker compose up}.
 *
 * <p>Configured by {@code BOOTSTRAP_INGESTION_KEYS="catalogue=ir_...,commandes=ir_..."}. Existing
 * services and keys are left untouched, so restarts are harmless.
 */
@Component
class DemoBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoBootstrap.class);

    private final MonitoredServiceRepository services;
    private final IngestionKeyRepository keys;
    private final MonitoredServiceService serviceService;
    private final JdbcTemplate jdbc;
    private final String config;

    DemoBootstrap(
            MonitoredServiceRepository services,
            IngestionKeyRepository keys,
            MonitoredServiceService serviceService,
            JdbcTemplate jdbc,
            @Value("${incidentradar.bootstrap-ingestion-keys:}") String config) {
        this.services = services;
        this.keys = keys;
        this.serviceService = serviceService;
        this.jdbc = jdbc;
        this.config = config;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!StringUtils.hasText(config)) {
            return;
        }
        for (String entry : config.split(",")) {
            String[] parts = entry.strip().split("=", 2);
            if (parts.length != 2) {
                throw new IllegalStateException("BOOTSTRAP_INGESTION_KEYS entries must look like name=ir_...");
            }
            String name = parts[0].strip();
            var parsed = IngestionKeyCodec.parse(parts[1])
                    .orElseThrow(() -> new IllegalStateException("Malformed ingestion key for service " + name));

            if (!services.existsByOrganizationIdAndName(Organization.DEFAULT_ID, name)) {
                var created = serviceService.create(
                        Organization.DEFAULT_ID,
                        new CreateServiceRequest(name, "Demo service", Environment.PRODUCTION));
                // A 99.5 % availability objective, so the SLO page has something to show from the start.
                jdbc.update("INSERT INTO slos (service_id, objective) VALUES (?, 0.995)", created.id());
                log.info("Created demo service {}", name);
            }
            if (keys.findByPrefix(parsed.prefix()).isEmpty()) {
                serviceService.registerKey(
                        services.findByOrganizationIdAndName(Organization.DEFAULT_ID, name)
                                .orElseThrow(),
                        parsed.fullKey());
                log.info("Registered ingestion key {} for service {}", parsed.prefix(), name);
            }
        }
        // The business metrics the demo order service sends, named for the reader (a team renames them freely).
        jdbc.update("""
                INSERT INTO metric_definitions (service_id, name, label, unit, aggregation)
                SELECT s.id, m.name, m.label, m.unit, 'SUM' FROM services s,
                       (VALUES ('orders', 'Commandes', ''), ('order_amount', 'Chiffre d''affaires', 'MAD')) m(name, label, unit)
                WHERE s.organization_id = ? AND s.name = 'commandes'
                ON CONFLICT (service_id, name) DO NOTHING
                """, Organization.DEFAULT_ID);
    }
}
