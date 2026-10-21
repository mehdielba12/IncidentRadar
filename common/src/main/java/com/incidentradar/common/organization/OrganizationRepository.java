package com.incidentradar.common.organization;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrganizationRepository extends JpaRepository<Organization, Long> {

    Optional<Organization> findBySsoDomain(String ssoDomain);

    Optional<Organization> findByStatusPageSlug(String statusPageSlug);
}
