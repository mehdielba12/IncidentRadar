package com.incidentradar.common.service;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MonitoredServiceRepository extends JpaRepository<MonitoredService, Long> {

    List<MonitoredService> findByOrganizationIdOrderByName(long organizationId);

    Optional<MonitoredService> findByIdAndOrganizationId(long id, long organizationId);

    Optional<MonitoredService> findByOrganizationIdAndName(long organizationId, String name);

    boolean existsByOrganizationIdAndName(long organizationId, String name);

    boolean existsByIdAndOrganizationId(long id, long organizationId);
}
