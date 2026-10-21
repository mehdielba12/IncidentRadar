package com.incidentradar.common.service;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IngestionKeyRepository extends JpaRepository<IngestionKey, Long> {

    @EntityGraph(attributePaths = "service")
    Optional<IngestionKey> findByPrefix(String prefix);

    List<IngestionKey> findByServiceIdOrderByIdDesc(Long serviceId);

    Optional<IngestionKey> findByIdAndServiceId(Long id, Long serviceId);
}
