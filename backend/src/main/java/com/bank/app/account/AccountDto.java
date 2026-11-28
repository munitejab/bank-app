package com.bank.app.account;

import java.math.BigDecimal;
import java.util.UUID;

public record AccountDto(UUID id, String accountNumber, BigDecimal balance, String currency) {
    public static AccountDto from(Account a) {
        return new AccountDto(a.getId(), a.getAccountNumber(), a.getBalance(), a.getCurrency());
    }
}
