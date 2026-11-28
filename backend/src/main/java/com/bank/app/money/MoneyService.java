package com.bank.app.money;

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
import com.bank.app.config.BankProperties;
import com.bank.app.idempotency.IdempotencyService;
import com.bank.app.ledger.LedgerEntry;
import com.bank.app.ledger.LedgerRepository;
import com.bank.app.ledger.TransactionType;
import com.bank.app.ledger.TxnDto;
import com.bank.app.transfer.NeftPolicy;
import com.bank.app.transfer.Transfer;
import com.bank.app.transfer.TransferMode;
import com.bank.app.transfer.TransferNotifier;
import com.bank.app.transfer.TransferRepository;
import com.bank.app.transfer.TransferResult;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * All balance changes go through here. Every public mutator is one DB transaction that:
 *   0. bounds lock/statement waits (a breach rolls everything back; retrying with the same key is safe),
 *   1. claims the idempotency key,
 *   2. takes row locks (SELECT ... FOR UPDATE) on the affected account(s),
 *   3. validates against the locked balance, mutates it, appends ledger rows and notifications.
 *
 * IMPS moves money sender -> receiver immediately. NEFT moves it sender -> NEFT clearing account now and
 * queues the transfer; the settlement worker later pays the receiver (see NeftSettlementService).
 */
@Service
public class MoneyService {

    private final AccountRepository accounts;
    private final AccountLocker locker;
    private final LedgerRepository ledger;
    private final TransferRepository transfers;
    private final IdempotencyService idempotency;
    private final BankProperties props;
    private final DbTimeouts timeouts;
    private final NeftPolicy neftPolicy;
    private final TransferNotifier notifier;
    private final Clock clock;
    private final AuditService audit;

    public MoneyService(AccountRepository accounts, AccountLocker locker, LedgerRepository ledger,
                        TransferRepository transfers, IdempotencyService idempotency, BankProperties props,
                        DbTimeouts timeouts, NeftPolicy neftPolicy, TransferNotifier notifier, Clock clock,
                        AuditService audit) {
        this.accounts = accounts;
        this.locker = locker;
        this.ledger = ledger;
        this.transfers = transfers;
        this.idempotency = idempotency;
        this.props = props;
        this.timeouts = timeouts;
        this.neftPolicy = neftPolicy;
        this.notifier = notifier;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public TxnDto deposit(UUID userId, UUID accountId, BigDecimal rawAmount, String description, String key) {
        timeouts.apply();
        BigDecimal amount = normalize(rawAmount, props.limits().maxTransaction());
        return idempotency.execute(userId, key, "DEPOSIT", fingerprint(accountId, amount, description),
                TxnDto.class, () -> {
                    Account account = lockOwned(userId, accountId);
                    account.credit(amount);
                    TxnDto dto = TxnDto.from(ledger.save(new LedgerEntry(account.getId(), TransactionType.DEPOSIT,
                            amount, account.getBalance(), description, null)));
                    audit.record(Entry.ok(AuditAction.DEPOSIT, userId, null, "ACCOUNT", account.getId(), "INR " + amount));
                    return dto;
                });
    }

    @Transactional
    public TxnDto withdraw(UUID userId, UUID accountId, BigDecimal rawAmount, String description, String key) {
        timeouts.apply();
        BigDecimal amount = normalize(rawAmount, props.limits().maxTransaction());
        return idempotency.execute(userId, key, "WITHDRAW", fingerprint(accountId, amount, description),
                TxnDto.class, () -> {
                    Account account = lockOwned(userId, accountId);
                    requireFunds(account, amount);
                    account.debit(amount);
                    TxnDto dto = TxnDto.from(ledger.save(new LedgerEntry(account.getId(), TransactionType.WITHDRAWAL,
                            amount, account.getBalance(), description, null)));
                    audit.record(Entry.ok(AuditAction.WITHDRAW, userId, null, "ACCOUNT", account.getId(), "INR " + amount));
                    return dto;
                });
    }

    /** Instant (IMPS) transfer. */
    @Transactional
    public TransferResult transfer(UUID userId, UUID fromAccountId, String toAccountNumber, BigDecimal rawAmount,
                                   String description, String key) {
        return transfer(userId, fromAccountId, toAccountNumber, rawAmount, description, key, TransferMode.IMPS);
    }

    @Transactional
    public TransferResult transfer(UUID userId, UUID fromAccountId, String toAccountNumber, BigDecimal rawAmount,
                                   String description, String key, TransferMode mode) {
        timeouts.apply();
        boolean neft = mode == TransferMode.NEFT;
        BigDecimal amount = normalize(rawAmount,
                neft ? props.limits().maxNeftTransaction() : props.limits().maxTransaction());
        String to = toAccountNumber.trim();
        // IMPS keeps its original fingerprint so keys issued before NEFT existed still replay correctly.
        String fp = neft ? fingerprint(fromAccountId, to, amount, description, "NEFT")
                : fingerprint(fromAccountId, to, amount, description);
        return idempotency.execute(userId, key, "TRANSFER", fp, TransferResult.class,
                () -> neft ? submitNeft(userId, fromAccountId, to, amount, description)
                        : sendImps(userId, fromAccountId, to, amount, description));
    }

    private TransferResult sendImps(UUID userId, UUID fromAccountId, String to, BigDecimal amount,
                                    String description) {
        UUID toId = resolveDestination(fromAccountId, to);

        // Deterministic lock order (lowest id first) => opposing transfers cannot deadlock.
        AccountLocker.Pair pair = locker.lockPair(fromAccountId, toId);
        Account from = pair.first();
        Account dest = pair.second();

        if (!from.getUserId().equals(userId)) {
            throw accountNotFound();
        }
        requireFunds(from, amount);

        from.debit(amount);
        dest.credit(amount);

        // Flushed immediately: the notification rows reference the transfer row.
        Transfer t = transfers.saveAndFlush(Transfer.imps(from.getId(), dest.getId(), amount, description));
        ledger.save(new LedgerEntry(from.getId(), TransactionType.TRANSFER_OUT, amount,
                from.getBalance(), description, t.getId()));
        ledger.save(new LedgerEntry(dest.getId(), TransactionType.TRANSFER_IN, amount,
                dest.getBalance(), description, t.getId()));
        notifier.impsCompleted(t, AccountParty.of(from), AccountParty.of(dest));
        audit.record(Entry.ok(AuditAction.TRANSFER_IMPS, userId, null, "TRANSFER", t.getId(),
                "INR " + amount + " to A/C " + AccountParty.of(dest).masked()));

        return new TransferResult(t.getId(), t.getStatus().name(), amount, to, from.getBalance(),
                t.getCreatedAt(), TransferMode.IMPS.name(), null);
    }

    /**
     * Debits the sender NOW (so the money cannot be spent twice while the transfer waits) and parks it in
     * the NEFT clearing account. The receiver is not touched until the settlement worker runs.
     */
    private TransferResult submitNeft(UUID userId, UUID fromAccountId, String to, BigDecimal amount,
                                      String description) {
        UUID toId = resolveDestination(fromAccountId, to);
        neftPolicy.requireCapacity();

        AccountLocker.Pair pair = locker.lockPair(fromAccountId, SystemAccounts.NEFT_CLEARING_ACCOUNT_ID);
        Account from = pair.first();
        Account clearing = pair.second();

        if (!from.getUserId().equals(userId)) {
            throw accountNotFound();
        }
        requireFunds(from, amount);

        from.debit(amount);
        clearing.credit(amount);

        Instant now = clock.instant();
        Transfer t = transfers.saveAndFlush(Transfer.neft(from.getId(), toId, amount, description,
                neftPolicy.settleAfter(now), neftPolicy.slaDeadline(now)));
        ledger.save(new LedgerEntry(from.getId(), TransactionType.TRANSFER_OUT, amount,
                from.getBalance(), description, t.getId()));
        ledger.save(new LedgerEntry(clearing.getId(), TransactionType.TRANSFER_IN, amount,
                clearing.getBalance(), description, t.getId()));

        AccountParty receiver = accounts.findPartyById(toId).orElseThrow(MoneyService::accountNotFound);
        notifier.neftQueued(t, AccountParty.of(from), receiver);
        audit.record(Entry.ok(AuditAction.NEFT_QUEUED, userId, null, "TRANSFER", t.getId(),
                "INR " + amount + " to A/C " + receiver.masked() + ", settles " + t.getSettleAfter()));

        return new TransferResult(t.getId(), t.getStatus().name(), amount, to, from.getBalance(),
                t.getCreatedAt(), TransferMode.NEFT.name(), t.getSettleAfter());
    }

    /** Looks the destination up by number. id only: never load an Account before its row lock is held. */
    private UUID resolveDestination(UUID fromAccountId, String toAccountNumber) {
        UUID toId = accounts.findIdByAccountNumber(toAccountNumber)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                        "Destination account not found"));
        if (toId.equals(SystemAccounts.NEFT_CLEARING_ACCOUNT_ID)) {
            // Internal account: behave exactly as if it did not exist.
            throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Destination account not found");
        }
        if (toId.equals(fromAccountId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SELF_TRANSFER", "Cannot transfer to the same account");
        }
        return toId;
    }

    @Transactional(readOnly = true)
    public PageDto<TxnDto> history(UUID userId, UUID accountId, int page, int size) {
        Account account = accounts.findById(accountId)
                .filter(a -> a.getUserId().equals(userId))
                .orElseThrow(MoneyService::accountNotFound);
        int safeSize = Math.min(Math.max(size, 1), 100);
        var result = ledger.findByAccountIdOrderByCreatedAtDescIdDesc(
                account.getId(), PageRequest.of(Math.max(page, 0), safeSize));
        return new PageDto<>(result.map(TxnDto::from).getContent(), result.getNumber(), result.getSize(),
                result.getTotalPages(), result.getTotalElements());
    }

    // ---- helpers ----

    private BigDecimal normalize(BigDecimal amount, BigDecimal limit) {
        if (amount == null || amount.signum() <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT", "Amount must be positive");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT", "At most 2 decimal places allowed");
        }
        BigDecimal scaled = amount.setScale(2);
        if (scaled.compareTo(limit) > 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "LIMIT_EXCEEDED",
                    "Amount exceeds the per-transaction limit of " + limit);
        }
        return scaled;
    }

    private Account lockOwned(UUID userId, UUID accountId) {
        Account a = locker.lock(accountId);
        if (!a.getUserId().equals(userId)) {
            throw accountNotFound(); // don't reveal that someone else's account exists
        }
        return a;
    }

    private static void requireFunds(Account account, BigDecimal amount) {
        if (account.getBalance().compareTo(amount) < 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_FUNDS", "Insufficient funds");
        }
    }

    private static ApiException accountNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Account not found");
    }

    private static String fingerprint(Object... parts) {
        StringBuilder sb = new StringBuilder();
        for (Object p : parts) {
            sb.append(p == null ? "" : p).append('|');
        }
        return sb.toString();
    }
}
