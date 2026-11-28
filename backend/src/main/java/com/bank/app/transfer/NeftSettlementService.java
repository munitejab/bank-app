package com.bank.app.transfer;

import com.bank.app.account.Account;
import com.bank.app.account.AccountLocker;
import com.bank.app.account.AccountParty;
import com.bank.app.account.AccountRepository;
import com.bank.app.account.SystemAccounts;
import com.bank.app.audit.AuditAction;
import com.bank.app.audit.AuditService;
import com.bank.app.audit.AuditService.Entry;
import com.bank.app.common.ApiException;
import com.bank.app.common.DbTimeouts;
import com.bank.app.common.Failures;
import com.bank.app.config.BankProperties;
import com.bank.app.ledger.LedgerEntry;
import com.bank.app.ledger.LedgerRepository;
import com.bank.app.ledger.TransactionType;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves queued NEFT money out of the clearing account: to the receiver (settlement) or back to the sender
 * (refund). Each transfer is processed in its OWN short transaction, so one bad transfer can never block
 * or roll back the others.
 *
 * Why this is safe without a "processing" status or lease:
 *  - the row is claimed with SELECT ... FOR UPDATE SKIP LOCKED, so two workers never touch the same transfer;
 *  - a crashed worker's lock vanishes with its transaction, the row is simply still PENDING and due;
 *  - a unique ledger index (see V3) makes a double credit/refund impossible even if all of the above failed;
 *  - failed attempts are recorded in a separate transaction and rescheduled with exponential backoff.
 *
 * The decision "settle or refund" is made fresh, from the locked row, on every attempt:
 *  refund  <=>  attempts exhausted OR the hard SLA deadline has passed OR settlement is impossible.
 */
@Service
public class NeftSettlementService {

    public enum Outcome { SETTLED, REFUNDED, SKIPPED }

    /** Snapshot used for monitoring: how many transfers are due and how long the oldest has been waiting. */
    public record Backlog(long due, Instant oldestDueSince) {}

    /** The clearing account must always equal the sum of pending NEFT transfers. */
    public record Reconciliation(BigDecimal clearingBalance, BigDecimal pendingTotal) {
        public boolean balanced() { return clearingBalance.compareTo(pendingTotal) == 0; }
    }

    private static final Duration REFUND_RETRY_CAP = Duration.ofSeconds(60);
    private static final long BASE_BACKOFF_SECONDS = 30;
    private static final String SYSTEM = "system:neft-worker";

    private final TransferRepository transfers;
    private final AccountRepository accounts;
    private final AccountLocker locker;
    private final LedgerRepository ledger;
    private final TransferNotifier notifier;
    private final DbTimeouts timeouts;
    private final JdbcTemplate jdbc;
    private final BankProperties.Neft cfg;
    private final Clock clock;
    private final AuditService audit;

    public NeftSettlementService(TransferRepository transfers, AccountRepository accounts, AccountLocker locker,
                                 LedgerRepository ledger, TransferNotifier notifier, DbTimeouts timeouts,
                                 JdbcTemplate jdbc, BankProperties props, Clock clock,
                                 AuditService audit) {
        this.transfers = transfers;
        this.accounts = accounts;
        this.locker = locker;
        this.ledger = ledger;
        this.notifier = notifier;
        this.timeouts = timeouts;
        this.jdbc = jdbc;
        this.cfg = props.neft();
        this.clock = clock;
        this.audit = audit;
    }

    /** Ids of pending NEFT transfers that are due, oldest first (FIFO within a window). */
    @Transactional(readOnly = true)
    public List<UUID> findDueIds(Instant now, int limit) {
        return jdbc.query(
                "SELECT id FROM transfers WHERE mode = 'NEFT' AND status = 'PENDING' AND next_attempt_at <= ? "
                        + "ORDER BY next_attempt_at, created_at LIMIT ?",
                (rs, i) -> rs.getObject(1, UUID.class), Timestamp.from(now), limit);
    }

    /**
     * Settles or refunds one transfer, atomically. Any exception rolls everything back (no half-moved
     * money); the caller records the failure via {@link #recordFailure} in a fresh transaction.
     */
    @Transactional(timeoutString = "${bank.neft.tx-timeout-seconds:30}")
    public Outcome process(UUID transferId) {
        timeouts.apply();
        Optional<Transfer> claimed = transfers.claimPending(transferId);
        if (claimed.isEmpty()) {
            return Outcome.SKIPPED; // already handled, or another worker holds it right now
        }
        Transfer t = claimed.get();
        Instant now = clock.instant();
        if (t.getNextAttemptAt().isAfter(now)) {
            return Outcome.SKIPPED; // rescheduled (backoff) since we listed it
        }
        if (t.mustRefund(now, cfg.maxAttempts())) {
            refund(t, now);
            return Outcome.REFUNDED;
        }
        settle(t, now);
        return Outcome.SETTLED;
    }

    /** clearing -> receiver. */
    private void settle(Transfer t, Instant now) {
        AccountLocker.Pair pair;
        try {
            pair = locker.lockPair(SystemAccounts.NEFT_CLEARING_ACCOUNT_ID, t.getToAccountId());
        } catch (ApiException e) {
            throw new PermanentSettlementException("the receiving account is not available", e);
        }
        Account clearing = pair.first();
        Account receiver = pair.second();
        debitClearing(clearing, t);
        receiver.credit(t.getAmount());

        ledger.save(new LedgerEntry(clearing.getId(), TransactionType.TRANSFER_OUT, t.getAmount(),
                clearing.getBalance(), t.getDescription(), t.getId()));
        ledger.save(new LedgerEntry(receiver.getId(), TransactionType.TRANSFER_IN, t.getAmount(),
                receiver.getBalance(), t.getDescription(), t.getId()));
        t.markCompleted(now);

        notifier.neftSettled(t, party(t.getFromAccountId()), AccountParty.of(receiver));
        audit.record(Entry.ok(AuditAction.NEFT_SETTLED, null, SYSTEM, "TRANSFER", t.getId(),
                "INR " + t.getAmount() + " credited to A/C " + AccountParty.of(receiver).masked()));
    }

    /** clearing -> sender: the revert path. Never touches the receiver. */
    private void refund(Transfer t, Instant now) {
        AccountLocker.Pair pair = locker.lockPair(SystemAccounts.NEFT_CLEARING_ACCOUNT_ID, t.getFromAccountId());
        Account clearing = pair.first();
        Account sender = pair.second();
        debitClearing(clearing, t);
        sender.credit(t.getAmount());

        ledger.save(new LedgerEntry(clearing.getId(), TransactionType.TRANSFER_OUT, t.getAmount(),
                clearing.getBalance(), t.getDescription(), t.getId()));
        ledger.save(new LedgerEntry(sender.getId(), TransactionType.TRANSFER_REFUND, t.getAmount(),
                sender.getBalance(), t.getDescription(), t.getId()));

        String reason = t.getFailureReason() != null ? t.getFailureReason()
                : !now.isBefore(t.getSlaDeadline()) ? "it could not be processed within the allowed time"
                : "it could not be processed after several attempts";
        t.markFailed(now, reason);

        notifier.neftFailed(t, AccountParty.of(sender), party(t.getToAccountId()), reason);
        audit.record(Entry.ok(AuditAction.NEFT_REFUNDED, null, SYSTEM, "TRANSFER", t.getId(),
                "INR " + t.getAmount() + " refunded to sender after " + t.getAttempts() + " failed attempts: " + reason));
    }

    private static void debitClearing(Account clearing, Transfer t) {
        if (clearing.getBalance().compareTo(t.getAmount()) < 0) {
            // Cannot happen unless the ledger invariant is broken. Fail loudly (never go negative / hide it).
            throw new IllegalStateException("Clearing account holds " + clearing.getBalance()
                    + " but transfer " + t.getId() + " needs " + t.getAmount() + " - ledger invariant violated");
        }
        clearing.debit(t.getAmount());
    }

    /**
     * Records a failed attempt in its OWN transaction (the failed one has rolled back) and reschedules.
     * Backoff is exponential, never pushes a retry past the SLA deadline (so the refund fires right on
     * time), and is short once we are in refund mode. The sender gets one "delayed" notification.
     *
     * @param permanent settlement can never succeed: skip the remaining retries and refund next pass
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(UUID transferId, Throwable error, boolean permanent, String userReason) {
        timeouts.apply();
        Optional<Transfer> claimed = transfers.claimPending(transferId);
        if (claimed.isEmpty()) {
            return; // finished or being handled elsewhere in the meantime: nothing to record
        }
        Transfer t = claimed.get();
        Instant now = clock.instant();

        if (permanent) {
            t.recordFailedAttempt(Failures.describe(error), now);
            t.forceRefund(userReason, cfg.maxAttempts(), now);
            audit.record(Entry.failed(AuditAction.NEFT_RETRY, null, SYSTEM, "TRANSFER", t.getId(),
                    "Cannot settle, refund scheduled: " + userReason));
            return;
        }

        int attemptNo = t.getAttempts() + 1;
        Duration backoff = Duration.ofSeconds(Math.min(
                BASE_BACKOFF_SECONDS << Math.min(attemptNo - 1, 20), cfg.maxBackoffSeconds()));
        boolean refundMode = attemptNo >= cfg.maxAttempts() || !now.isBefore(t.getSlaDeadline());
        if (refundMode && backoff.compareTo(REFUND_RETRY_CAP) > 0) {
            backoff = REFUND_RETRY_CAP; // money is waiting to go back: retry quickly
        }
        Instant next = now.plus(backoff);
        if (now.isBefore(t.getSlaDeadline()) && next.isAfter(t.getSlaDeadline())) {
            next = t.getSlaDeadline(); // wake up exactly at the deadline so the refund is on time
        }
        t.recordFailedAttempt(Failures.describe(error), next);
        audit.record(Entry.failed(AuditAction.NEFT_RETRY, null, SYSTEM, "TRANSFER", t.getId(),
                "Attempt " + attemptNo + " failed (" + (Failures.isTransient(error) ? "transient" : "unexpected")
                        + "), retry at " + next));

        if (attemptNo == 1) {
            notifier.neftDelayed(t, party(t.getFromAccountId()));
        }
    }

    @Transactional(readOnly = true)
    public Backlog backlog(Instant now) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) AS due, MIN(settle_after) AS oldest FROM transfers "
                        + "WHERE mode = 'NEFT' AND status = 'PENDING' AND settle_after <= ?",
                (rs, i) -> new Backlog(rs.getLong("due"),
                        rs.getTimestamp("oldest") == null ? null : rs.getTimestamp("oldest").toInstant()),
                Timestamp.from(now));
    }

    /** One statement = one consistent snapshot, so in-flight submissions cannot cause a false alarm. */
    @Transactional(readOnly = true)
    public Reconciliation reconcile() {
        return jdbc.queryForObject(
                "SELECT (SELECT balance FROM accounts WHERE id = ?) AS clearing, "
                        + "(SELECT COALESCE(SUM(amount), 0) FROM transfers WHERE mode = 'NEFT' AND status = 'PENDING') AS pending",
                (rs, i) -> new Reconciliation(rs.getBigDecimal("clearing"), rs.getBigDecimal("pending")),
                SystemAccounts.NEFT_CLEARING_ACCOUNT_ID);
    }

    private AccountParty party(UUID accountId) {
        return accounts.findPartyById(accountId)
                .orElseThrow(() -> new IllegalStateException("Account " + accountId + " vanished"));
    }
}
