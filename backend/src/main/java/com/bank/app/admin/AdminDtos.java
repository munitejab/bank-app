package com.bank.app.admin;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read models for the admin console. Admin-only; may contain technical detail customers never see. */
public final class AdminDtos {
    private AdminDtos() {}

    /** level: OK, WARN or CRIT. */
    public record Check(String name, String level, String message) {}

    public record Queue(long pending, BigDecimal pendingAmount, long dueNow, long retrying, long pastSla,
                        Instant oldestDueSince, BigDecimal clearingBalance) {}

    public record Activity(long users, long transfers24h, long imps24h, long neft24h, BigDecimal volume24h,
                           long neftSettled24h, long neftRefunded24h, long failedLogins24h, long rejected24h) {}

    public record WorkerInfo(boolean enabled, boolean alive, Instant lastRunAt, Long lastRunMillis,
                             Integer settled, Integer refunded, Integer failedAttempts) {}

    /** Null numbers mean "this metric is not available", never zero. */
    public record Technical(long uptimeSeconds, long heapUsedMb, long heapMaxMb, Integer dbConnectionsActive,
                            Integer dbConnectionsMax, Integer dbConnectionsPending, long httpRequests,
                            long http4xx, long http5xx, Double httpMeanMs, Double httpMaxMs) {}

    public record HourBucket(Instant hour, long imps, long neft) {}

    /** status = worst level among checks. */
    public record Overview(Instant generatedAt, String status, List<Check> checks, Queue queue, Activity activity,
                           WorkerInfo worker, Technical technical, List<HourBucket> hourly) {}

    // ---- reconciliation ----
    public record ClearingCheck(BigDecimal clearingBalance, BigDecimal pendingTotal, boolean balanced) {}

    /** All balances together must equal deposits minus withdrawals: transfers only move money, never make it. */
    public record ConservationCheck(BigDecimal totalBalances, BigDecimal depositsMinusWithdrawals, boolean balanced) {}

    public record AccountMismatch(UUID accountId, String accountNumber, BigDecimal balance, BigDecimal ledgerNet) {}

    public record LegMismatch(UUID transferId, String mode, String status, int legs, int expectedLegs) {}

    public record Reconciliation(Instant generatedAt, boolean allClear, ClearingCheck clearing,
                                 ConservationCheck conservation, long accountMismatchCount,
                                 List<AccountMismatch> accountMismatches, long legMismatchCount,
                                 List<LegMismatch> legMismatches) {}

    // ---- transfers ----
    /** reason is set only for the "needs attention" list: PAST_SLA, RETRYING or OVERDUE. */
    public record AdminTransfer(UUID id, String mode, String status, BigDecimal amount, String fromAccount,
                                String toAccount, Instant createdAt, Instant settleAfter, Instant slaDeadline,
                                Instant nextAttemptAt, int attempts, String lastError, String failureReason,
                                String reason) {}

    // ---- audit ----
    public record AuditRow(UUID id, Instant createdAt, String action, String outcome, String actor,
                           String targetType, String targetId, String detail, String ip) {}
}
