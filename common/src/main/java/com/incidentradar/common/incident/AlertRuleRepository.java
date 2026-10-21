package com.incidentradar.common.incident;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertRuleRepository extends JpaRepository<AlertRule, Long> {

    /** Every organization's enabled rules, for the worker. */
    List<AlertRule> findByEnabledTrueOrderById();

    List<AlertRule> findByOrganizationIdOrderById(long organizationId);

    Optional<AlertRule> findByIdAndOrganizationId(long id, long organizationId);
}
