package com.bank.app.account;

import com.bank.app.common.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ONE place that decides lock order when two accounts are needed. Everything that locks two accounts
 * (IMPS, NEFT submit, NEFT settlement, refunds) goes through here, lowest id first, so no combination of
 * concurrent operations can deadlock.
 */
@Component
public class AccountLocker {

    public record Pair(Account first, Account second) {}

    private final AccountRepository accounts;

    public AccountLocker(AccountRepository accounts) {
        this.accounts = accounts;
    }

    /** Locks both rows and returns them in the order the caller asked for (a, b), not lock order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Pair lockPair(UUID a, UUID b) {
        UUID low = a.compareTo(b) < 0 ? a : b;
        UUID high = low.equals(a) ? b : a;
        Account lowAcc = lock(low);
        Account highAcc = lock(high);
        return low.equals(a) ? new Pair(lowAcc, highAcc) : new Pair(highAcc, lowAcc);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Account lock(UUID id) {
        return accounts.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Account not found"));
    }
}
