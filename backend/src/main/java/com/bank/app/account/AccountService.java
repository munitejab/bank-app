package com.bank.app.account;

import com.bank.app.common.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    private final AccountRepository accounts;

    public AccountService(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Transactional
    public Account createFor(UUID userId) {
        String number = Long.toString(accounts.nextAccountNumber());
        return accounts.save(new Account(userId, number));
    }

    @Transactional(readOnly = true)
    public AccountDto getByUser(UUID userId) {
        return accounts.findByUserId(userId)
                .map(AccountDto::from)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Account not found"));
    }
}
