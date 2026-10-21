package com.incidentradar.api.service;

import com.incidentradar.api.service.ServiceDtos.CreateServiceRequest;
import com.incidentradar.api.service.ServiceDtos.CreatedKeyResponse;
import com.incidentradar.api.service.ServiceDtos.KeyResponse;
import com.incidentradar.api.service.ServiceDtos.ServiceResponse;
import com.incidentradar.api.service.ServiceDtos.UpdateServiceRequest;
import com.incidentradar.common.service.Environment;
import com.incidentradar.common.service.IngestionKey;
import com.incidentradar.common.service.IngestionKeyRepository;
import com.incidentradar.common.service.MonitoredService;
import com.incidentradar.common.service.MonitoredServiceRepository;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MonitoredServiceService {

    private final MonitoredServiceRepository services;
    private final IngestionKeyRepository keys;

    public MonitoredServiceService(MonitoredServiceRepository services, IngestionKeyRepository keys) {
        this.services = services;
        this.keys = keys;
    }

    @Transactional(readOnly = true)
    public List<ServiceResponse> list(long organizationId, Environment environment) {
        return services.findByOrganizationIdOrderByName(organizationId).stream()
                .filter(s -> environment == null || s.getEnvironment() == environment)
                .map(ServiceResponse::from)
                .toList();
    }

    @Transactional
    public ServiceResponse create(long organizationId, CreateServiceRequest request) {
        if (services.existsByOrganizationIdAndName(organizationId, request.name())) {
            throw nameInUse();
        }
        String description =
                request.description() == null ? "" : request.description().strip();
        try {
            return ServiceResponse.from(services.saveAndFlush(
                    new MonitoredService(organizationId, request.name(), description, request.environment())));
        } catch (DataIntegrityViolationException e) {
            throw nameInUse();
        }
    }

    @Transactional
    public ServiceResponse update(long organizationId, long id, UpdateServiceRequest request) {
        var service = find(organizationId, id);
        if (request.description() != null) {
            service.setDescription(request.description().strip());
        }
        if (request.environment() != null) {
            service.setEnvironment(request.environment());
        }
        if (request.active() != null) {
            // A disabled service's keys are refused at ingestion (see IngestionKeyFilter).
            service.setActive(request.active());
        }
        return ServiceResponse.from(service);
    }

    @Transactional(readOnly = true)
    public List<KeyResponse> listKeys(long organizationId, long serviceId) {
        find(organizationId, serviceId);
        return keys.findByServiceIdOrderByIdDesc(serviceId).stream()
                .map(KeyResponse::from)
                .toList();
    }

    @Transactional
    public CreatedKeyResponse createKey(long organizationId, long serviceId) {
        return registerKey(find(organizationId, serviceId), IngestionKeyCodec.generate());
    }

    /** Registers a key whose value was generated elsewhere (demo bootstrap). */
    @Transactional
    public CreatedKeyResponse registerKey(MonitoredService service, String fullKey) {
        var parsed = IngestionKeyCodec.parse(fullKey)
                .orElseThrow(() -> new IllegalArgumentException("Malformed ingestion key"));
        var key = keys.save(new IngestionKey(service, parsed.prefix(), IngestionKeyCodec.hash(parsed.fullKey())));
        return new CreatedKeyResponse(key.getId(), key.getPrefix(), parsed.fullKey(), key.getCreatedAt());
    }

    @Transactional
    public KeyResponse revokeKey(long organizationId, long serviceId, long keyId) {
        find(organizationId, serviceId);
        var key = keys.findByIdAndServiceId(keyId, serviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Key not found"));
        key.revoke();
        return KeyResponse.from(key);
    }

    /**
     * For the features that take a service id (silences, rules, objectives…): 404 unless it is a service of this
     * organization. A service of another organization gets the same answer, so its existence is not revealed.
     */
    public void requireService(long organizationId, long serviceId) {
        if (!services.existsByIdAndOrganizationId(serviceId, organizationId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
        }
    }

    /** 404 for a service of another organization too: its existence is not revealed. */
    private MonitoredService find(long organizationId, long id) {
        return services.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found"));
    }

    private static ResponseStatusException nameInUse() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Service name already in use");
    }
}
