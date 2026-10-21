package com.incidentradar.common.user;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    boolean existsByOrganizationIdAndRole(long organizationId, Role role);

    List<User> findByOrganizationIdOrderById(long organizationId);

    Optional<User> findByIdAndOrganizationId(long id, long organizationId);
}
