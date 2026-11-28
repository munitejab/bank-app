package com.bank.app.common;

import com.bank.app.config.BankProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bounds how long a money transaction may wait for a lock or run a statement. Without this a stuck
 * transaction elsewhere would make requests (or the settlement worker) hang while holding connections.
 * The limits last only for the current transaction (SET LOCAL), so pooled connections stay clean.
 * A breach rolls the whole transaction back, so no money has moved and a retry is safe.
 */
@Component
public class DbTimeouts {

    private final JdbcTemplate jdbc;
    private final BankProperties.Neft cfg;

    public DbTimeouts(JdbcTemplate jdbc, BankProperties props) {
        this.jdbc = jdbc;
        this.cfg = props.neft();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void apply() {
        // Numeric config values only, so building the statement is injection-safe (SET cannot take parameters).
        jdbc.execute("SET LOCAL lock_timeout = " + cfg.lockTimeoutMs());
        jdbc.execute("SET LOCAL statement_timeout = " + cfg.statementTimeoutMs());
    }
}
