package com.bank.app.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** At startup, creates the initial admin if ADMIN_EMAIL and ADMIN_PASSWORD are set. Does nothing otherwise. */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private final AdminBootstrapService bootstrap;
    private final String email;
    private final String password;

    public AdminBootstrapRunner(AdminBootstrapService bootstrap,
                                @Value("${bank.admin.email:}") String email,
                                @Value("${bank.admin.password:}") String password) {
        this.bootstrap = bootstrap;
        this.email = email;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (email.isBlank() || password.isBlank()) {
            return; // not configured: normal for most runs
        }
        try {
            AdminBootstrapService.Result result = bootstrap.ensureAdmin(email, password);
            switch (result) {
                case CREATED -> log.info("Initial administrator created: {}", email);
                case ALREADY_ADMIN -> log.debug("Administrator {} already exists", email);
                case EXISTING_USER_NOT_PROMOTED -> log.warn(
                        "ADMIN_EMAIL {} belongs to an existing non-admin user; NOT promoting it. Use a different address.", email);
                case REJECTED -> log.error("ADMIN_EMAIL/ADMIN_PASSWORD rejected (valid email and a password of "
                        + "{}-72 characters are required); no administrator created", AdminBootstrapService.MIN_PASSWORD_LENGTH);
            }
        } catch (Exception e) {
            log.error("Could not create the initial administrator: {}", e.toString());
        }
    }
}
