package com.bank.app.transfer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A transfer between two customer accounts. IMPS transfers are born COMPLETED. NEFT transfers are born
 * PENDING (this row is the queue entry) and move to COMPLETED or FAILED exactly once; every other
 * transition is rejected.
 */
@Entity
@Table(name = "transfers")
public class Transfer {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "from_account_id", nullable = false)
    private UUID fromAccountId;

    @Column(name = "to_account_id", nullable = false)
    private UUID toAccountId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferMode mode;

    private String description;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "settle_after")
    private Instant settleAfter;

    @Column(name = "sla_deadline")
    private Instant slaDeadline;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error")
    private String lastError;

    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "failure_reason")
    private String failureReason;

    protected Transfer() {}

    private Transfer(UUID fromAccountId, UUID toAccountId, BigDecimal amount, String description) {
        this.fromAccountId = fromAccountId;
        this.toAccountId = toAccountId;
        this.amount = amount;
        this.description = description;
    }

    /** An instant transfer: money has already moved, so it is COMPLETED from the start. */
    public static Transfer imps(UUID from, UUID to, BigDecimal amount, String description) {
        Transfer t = new Transfer(from, to, amount, description);
        t.mode = TransferMode.IMPS;
        t.status = TransferStatus.COMPLETED;
        t.settledAt = t.createdAt;
        return t;
    }

    /** A queued transfer: the sender has been debited into clearing, the receiver is paid at settleAfter. */
    public static Transfer neft(UUID from, UUID to, BigDecimal amount, String description,
                                Instant settleAfter, Instant slaDeadline) {
        Transfer t = new Transfer(from, to, amount, description);
        t.mode = TransferMode.NEFT;
        t.status = TransferStatus.PENDING;
        t.settleAfter = settleAfter;
        t.slaDeadline = slaDeadline;
        t.nextAttemptAt = settleAfter;
        return t;
    }

    public void markCompleted(Instant now) {
        requirePending("complete");
        this.status = TransferStatus.COMPLETED;
        this.settledAt = now;
        this.lastError = null;
    }

    public void markFailed(Instant now, String reason) {
        requirePending("fail");
        this.status = TransferStatus.FAILED;
        this.settledAt = now;
        this.failureReason = truncate(reason, 500);
    }

    /** A settlement/refund attempt failed: count it, remember why (technical), and schedule the next try. */
    public void recordFailedAttempt(String technicalError, Instant nextAttemptAt) {
        requirePending("retry");
        this.attempts++;
        this.lastError = truncate(technicalError, 500);
        this.nextAttemptAt = nextAttemptAt;
    }

    /** Settlement is impossible: skip the remaining retries so the next pass refunds the sender. */
    public void forceRefund(String userReason, int maxAttempts, Instant now) {
        requirePending("refund");
        this.attempts = Math.max(this.attempts, maxAttempts);
        this.failureReason = truncate(userReason, 500);
        this.nextAttemptAt = now;
    }

    private void requirePending(String action) {
        if (status != TransferStatus.PENDING) {
            throw new IllegalStateException("Cannot " + action + " transfer " + id + " in status " + status);
        }
    }

    /** True once the transfer has used up its attempts or run past its hard deadline: refund instead of retry. */
    public boolean mustRefund(Instant now, int maxAttempts) {
        return attempts >= maxAttempts || (slaDeadline != null && !now.isBefore(slaDeadline));
    }

    static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    public UUID getId() { return id; }
    public UUID getFromAccountId() { return fromAccountId; }
    public UUID getToAccountId() { return toAccountId; }
    public BigDecimal getAmount() { return amount; }
    public TransferStatus getStatus() { return status; }
    public TransferMode getMode() { return mode; }
    public String getDescription() { return description; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getSettleAfter() { return settleAfter; }
    public Instant getSlaDeadline() { return slaDeadline; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public int getAttempts() { return attempts; }
    public Instant getSettledAt() { return settledAt; }
    public String getFailureReason() { return failureReason; }
}
