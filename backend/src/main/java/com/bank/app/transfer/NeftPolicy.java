package com.bank.app.transfer;

import com.bank.app.common.ApiException;
import com.bank.app.config.BankProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** When a NEFT transfer may settle, when it must be resolved by, and whether we can still take more. */
@Component
public class NeftPolicy {

    private final BankProperties.Neft cfg;
    private final Clock clock;
    private final JdbcTemplate jdbc;

    public NeftPolicy(BankProperties props, Clock clock, JdbcTemplate jdbc) {
        this.cfg = props.neft();
        this.clock = clock;
        this.jdbc = jdbc;
    }

    public Instant settleAfter(Instant submittedAt) {
        return NeftWindow.nextWindow(submittedAt, cfg.zoneId(), cfg.windowMinutes());
    }

    public Instant slaDeadline(Instant submittedAt) {
        return submittedAt.plus(cfg.sla());
    }

    /**
     * Admission control. If the worker has fallen behind (many transfers are long overdue) we refuse new
     * NEFT instead of accepting a promise we may not be able to keep within the SLA. The count is bounded
     * by LIMIT, so this stays cheap however large the backlog is. Nothing has moved when this throws.
     */
    public void requireCapacity() {
        Instant overdueBefore = clock.instant().minus(Duration.ofMinutes(cfg.admissionOverdueMinutes()));
        Integer overdue = jdbc.queryForObject(
                "SELECT COUNT(*) FROM (SELECT 1 FROM transfers WHERE mode = 'NEFT' AND status = 'PENDING' "
                        + "AND next_attempt_at <= ? LIMIT ?) overdue",
                Integer.class, Timestamp.from(overdueBefore), cfg.admissionMaxOverdue());
        if (overdue != null && overdue >= cfg.admissionMaxOverdue()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "NEFT_UNAVAILABLE",
                    "NEFT transfers are temporarily unavailable. Please use IMPS or try again later.");
        }
    }
}
