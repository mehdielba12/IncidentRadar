package com.incidentradar.api.user;

import com.incidentradar.common.organization.Organization;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Creates the first administrator of the default organization on startup, from environment variables,
 * when it has no administrator yet. Other organizations get theirs at sign-up.
 */
@Component
class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository users;
    private final UserService userService;
    private final String email;
    private final String password;

    AdminBootstrap(
            UserRepository users,
            UserService userService,
            @Value("${incidentradar.bootstrap-admin.email:}") String email,
            @Value("${incidentradar.bootstrap-admin.password:}") String password) {
        this.users = users;
        this.userService = userService;
        this.email = email;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (users.existsByOrganizationIdAndRole(Organization.DEFAULT_ID, Role.ADMIN)) {
            return;
        }
        if (!StringUtils.hasText(email) || !StringUtils.hasText(password)) {
            log.warn(
                    "No administrator account exists. Set BOOTSTRAP_ADMIN_EMAIL and BOOTSTRAP_ADMIN_PASSWORD to create one.");
            return;
        }
        if (password.length() < UserService.PASSWORD_MIN_LENGTH) {
            throw new IllegalStateException(
                    "BOOTSTRAP_ADMIN_PASSWORD must be at least " + UserService.PASSWORD_MIN_LENGTH + " characters");
        }
        userService.create(
                Organization.DEFAULT_ID, new CreateUserRequest(email, "Administrator", Role.ADMIN, password));
        log.info("Created initial administrator account {}", email);
    }
}
