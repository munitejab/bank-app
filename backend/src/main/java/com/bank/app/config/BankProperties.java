package com.bank.app.config;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "bank")
public record BankProperties(Jwt jwt, String corsOrigins, boolean cookieSecure, Limits limits, Neft neft) {

    public record Jwt(String secret, long accessTtlMinutes, long refreshTtlDays) {}

    /** maxTransaction applies to deposits, withdrawals and IMPS; NEFT has its own (higher) limit. */
    public record Limits(BigDecimal maxTransaction, BigDecimal maxNeftTransaction) {}

    /**
     * @param windowMinutes        NEFT settles in batch windows every N minutes (must divide 60)
     * @param zone                 time zone the windows are aligned to
     * @param slaHours             hard deadline: a NEFT transfer still unsettled after this is refunded
     * @param maxAttempts          settlement attempts before the transfer is failed and refunded
     * @param batchSize            transfers fetched per worker iteration
     * @param pollIntervalMs       pause between worker runs
     * @param workerEnabled        turn the scheduled worker off (tests drive it by hand)
     * @param lockTimeoutMs        max wait for a row lock inside money transactions
     * @param statementTimeoutMs   max run time of one SQL statement inside money transactions
     * @param txTimeoutSeconds     max total time of one settlement/refund transaction
     * @param maxBackoffSeconds    cap for the exponential retry delay after a failed attempt
     * @param admissionOverdueMinutes  a pending transfer older than this past its window counts as "overdue"
     * @param admissionMaxOverdue      stop accepting NEFT while at least this many transfers are overdue
     */
    public record Neft(int windowMinutes, String zone, int slaHours, int maxAttempts, int batchSize,
                       long pollIntervalMs, boolean workerEnabled, long lockTimeoutMs, long statementTimeoutMs,
                       int txTimeoutSeconds, long maxBackoffSeconds, int admissionOverdueMinutes,
                       int admissionMaxOverdue) {

        /** Fail fast at startup on a nonsensical configuration instead of misbehaving with real money. */
        public Neft {
            if (windowMinutes <= 0 || 60 % windowMinutes != 0) {
                throw new IllegalArgumentException("bank.neft.window-minutes must divide 60, got " + windowMinutes);
            }
            if (slaHours <= 0 || maxAttempts <= 0 || batchSize <= 0 || pollIntervalMs <= 0
                    || lockTimeoutMs <= 0 || statementTimeoutMs <= 0 || txTimeoutSeconds <= 0
                    || maxBackoffSeconds <= 0 || admissionOverdueMinutes <= 0 || admissionMaxOverdue <= 0) {
                throw new IllegalArgumentException("bank.neft.* numeric settings must all be positive");
            }
            try {
                ZoneId.of(zone);
            } catch (DateTimeException | NullPointerException e) {
                throw new IllegalArgumentException("bank.neft.zone is not a valid time zone: " + zone, e);
            }
        }

        public ZoneId zoneId() { return ZoneId.of(zone); }
        public Duration sla() { return Duration.ofHours(slaHours); }
    }
}
